locals {
  name = "railflow-${var.environment}"
  azs  = slice(data.aws_availability_zones.available.names, 0, 3)
}

data "aws_availability_zones" "available" {
  state = "available"
}

# ----------------------------------------------------------------------------- network
module "vpc" {
  source  = "terraform-aws-modules/vpc/aws"
  version = "~> 5.13"

  name             = local.name
  cidr             = var.vpc_cidr
  azs              = local.azs
  private_subnets  = [for i, _ in local.azs : cidrsubnet(var.vpc_cidr, 4, i)]
  public_subnets   = [for i, _ in local.azs : cidrsubnet(var.vpc_cidr, 8, 48 + i)]
  database_subnets = [for i, _ in local.azs : cidrsubnet(var.vpc_cidr, 8, 64 + i)]

  enable_nat_gateway     = true
  one_nat_gateway_per_az = true   # no single-AZ egress dependency
  enable_dns_hostnames   = true

  public_subnet_tags  = { "kubernetes.io/role/elb" = 1 }
  private_subnet_tags = { "kubernetes.io/role/internal-elb" = 1 }
}

# ----------------------------------------------------------------------------- compute
module "eks" {
  source  = "terraform-aws-modules/eks/aws"
  version = "~> 20.24"

  cluster_name                             = local.name
  cluster_version                          = var.eks_version
  vpc_id                                   = module.vpc.vpc_id
  subnet_ids                               = module.vpc.private_subnets
  cluster_endpoint_public_access           = true
  enable_cluster_creator_admin_permissions = true
  enable_irsa                              = true

  cluster_addons = {
    coredns                = {}
    kube-proxy             = {}
    vpc-cni                = {}
    eks-pod-identity-agent = {}
  }

  eks_managed_node_groups = {
    apps = {
      instance_types = var.node_instance_types
      min_size       = 3
      max_size       = 12
      desired_size   = 3
      capacity_type  = "ON_DEMAND"
    }
  }
}

resource "aws_ecr_repository" "service" {
  for_each             = toset(var.services)
  name                 = "railflow/${each.key}"
  image_tag_mutability = "IMMUTABLE"
  image_scanning_configuration { scan_on_push = true }
}

resource "aws_ecr_lifecycle_policy" "service" {
  for_each   = aws_ecr_repository.service
  repository = each.value.name
  policy = jsonencode({
    rules = [{
      rulePriority = 1, description = "keep last 30 images",
      selection    = { tagStatus = "any", countType = "imageCountMoreThan", countNumber = 30 },
      action       = { type = "expire" }
    }]
  })
}

# ----------------------------------------------------------------------------- PostgreSQL (one instance, one DB per service)
resource "random_password" "db" {
  length  = 32
  special = false
}

resource "aws_security_group" "data" {
  name   = "${local.name}-data"
  vpc_id = module.vpc.vpc_id
  ingress {
    description     = "EKS nodes to data stores"
    from_port       = 0
    to_port         = 65535
    protocol        = "tcp"
    security_groups = [module.eks.node_security_group_id]
  }
  egress {
    from_port   = 0
    to_port     = 0
    protocol    = "-1"
    cidr_blocks = ["0.0.0.0/0"]
  }
}

module "rds" {
  source  = "terraform-aws-modules/rds/aws"
  version = "~> 6.9"

  identifier                  = local.name
  engine                      = "postgres"
  engine_version              = "16.4"
  family                      = "postgres16"
  major_engine_version        = "16"
  instance_class              = var.db_instance_class
  allocated_storage           = 100
  max_allocated_storage       = 500
  storage_encrypted           = true
  multi_az                    = true
  username                    = "railflow"
  password                    = random_password.db.result
  manage_master_user_password = false
  port                        = 5432

  db_subnet_group_name   = module.vpc.database_subnet_group_name
  vpc_security_group_ids = [aws_security_group.data.id]

  backup_retention_period         = 14
  deletion_protection             = true
  performance_insights_enabled    = true
  enabled_cloudwatch_logs_exports = ["postgresql"]
  parameters = [
    { name = "log_min_duration_statement", value = "250" },
  ]
}

# ----------------------------------------------------------------------------- Redis (seat locks + cache + rate limiting)
resource "aws_elasticache_subnet_group" "redis" {
  name       = local.name
  subnet_ids = module.vpc.private_subnets
}

resource "aws_elasticache_replication_group" "redis" {
  replication_group_id       = local.name
  description                = "RailFlow seat locks, cache and rate limiter"
  engine                     = "redis"
  engine_version             = "7.1"
  node_type                  = var.redis_node_type
  num_cache_clusters         = 2      # primary + replica in another AZ
  automatic_failover_enabled = true
  multi_az_enabled           = true
  subnet_group_name          = aws_elasticache_subnet_group.redis.name
  security_group_ids         = [aws_security_group.data.id]
  at_rest_encryption_enabled = true
  transit_encryption_enabled = false  # enable together with spring.data.redis.ssl.enabled=true
  parameter_group_name       = "default.redis7"
  snapshot_retention_limit   = 3
}

# ----------------------------------------------------------------------------- Kafka
resource "aws_msk_cluster" "kafka" {
  cluster_name           = local.name
  kafka_version          = "3.6.0"
  number_of_broker_nodes = 3

  broker_node_group_info {
    instance_type   = var.kafka_instance_type
    client_subnets  = module.vpc.private_subnets
    security_groups = [aws_security_group.data.id]
    storage_info {
      ebs_storage_info { volume_size = 200 }
    }
  }

  encryption_info {
    encryption_in_transit {
      client_broker = "TLS_PLAINTEXT"
      in_cluster    = true
    }
  }

  configuration_info {
    arn      = aws_msk_configuration.kafka.arn
    revision = aws_msk_configuration.kafka.latest_revision
  }
}

resource "aws_msk_configuration" "kafka" {
  name           = local.name
  kafka_versions = ["3.6.0"]
  server_properties = <<-PROPS
    auto.create.topics.enable=false
    default.replication.factor=3
    min.insync.replicas=2
    unclean.leader.election.enable=false
  PROPS
}

# ----------------------------------------------------------------------------- secrets (consumed by External Secrets Operator)
# RS256 signing key for auth-service. Lives in Terraform state, so the state backend must be encrypted (S3 + KMS)
# and access-restricted. Rotate with `terraform apply -replace=tls_private_key.jwt`: the new key gets a new kid
# and verifiers pick it up from the JWKS automatically.
resource "tls_private_key" "jwt" {
  algorithm = "RSA"
  rsa_bits  = 3072
}

resource "aws_secretsmanager_secret" "jwt_signing" {
  name = "railflow/${var.environment}/jwt-signing"
}

resource "aws_secretsmanager_secret_version" "jwt_signing" {
  secret_id     = aws_secretsmanager_secret.jwt_signing.id
  secret_string = jsonencode({ JWT_PRIVATE_KEY = tls_private_key.jwt.private_key_pem_pkcs8 })
}

# RailRadar API key for train-service. The value is set out-of-band (console/CLI) so it never enters Terraform
# state; the External Secrets operator syncs it into the railflow-railradar Kubernetes secret.
resource "aws_secretsmanager_secret" "railradar" {
  name = "railflow/${var.environment}/railradar"
}

resource "aws_secretsmanager_secret" "app" {
  name = "railflow/${var.environment}"
}

resource "aws_secretsmanager_secret_version" "app" {
  secret_id = aws_secretsmanager_secret.app.id
  secret_string = jsonencode({
    DB_USER        = "railflow"
    DB_PASSWORD    = random_password.db.result
    ADMIN_EMAIL    = "admin@railflow.dev"
    ADMIN_PASSWORD = "set-me-in-secrets-manager"
    # RAZORPAY_KEY_ID / RAZORPAY_KEY_SECRET / RAZORPAY_WEBHOOK_SECRET / SMTP_USER / SMTP_PASSWORD
    # are added out-of-band so they never pass through Terraform state.
  })
  lifecycle { ignore_changes = [secret_string] }
}
