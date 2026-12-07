variable "region" {
  type    = string
  default = "ap-south-1"
}

variable "environment" {
  type    = string
  default = "prod"
}

variable "vpc_cidr" {
  type    = string
  default = "10.40.0.0/16"
}

variable "eks_version" {
  type    = string
  default = "1.30"
}

variable "node_instance_types" {
  type    = list(string)
  default = ["m6i.large"]
}

variable "db_instance_class" {
  type    = string
  default = "db.r6g.large"
}

variable "redis_node_type" {
  type    = string
  default = "cache.r6g.large"
}

variable "kafka_instance_type" {
  type    = string
  default = "kafka.m5.large"
}

variable "services" {
  type = list(string)
  default = ["api-gateway", "auth-service", "train-service", "booking-service",
  "payment-service", "notification-service", "analytics-service", "web-app"]
}
