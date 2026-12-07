output "cluster_name" { value = module.eks.cluster_name }
output "rds_endpoint" { value = module.rds.db_instance_address }
output "redis_endpoint" { value = aws_elasticache_replication_group.redis.primary_endpoint_address }
output "msk_bootstrap" { value = aws_msk_cluster.kafka.bootstrap_brokers }
output "ecr_repositories" { value = { for k, r in aws_ecr_repository.service : k => r.repository_url } }
output "kubeconfig_command" { value = "aws eks update-kubeconfig --region ${var.region} --name ${module.eks.cluster_name}" }
