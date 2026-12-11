variable "project_id" {
  type    = string
  default = "wireplatformservice"
}

variable "create_project" {
  description = "true: Terraform creates the project (needs billing_account and org_id or folder_id). false: the project already exists."
  type        = bool
  default     = true
}

variable "billing_account" {
  description = "Billing account id XXXXXX-XXXXXX-XXXXXX (required when create_project = true)"
  type        = string
  default     = ""
}

variable "org_id" {
  type    = string
  default = ""
}

variable "folder_id" {
  type    = string
  default = ""
}

variable "regions" {
  description = "Deployments are limited to these two regions."
  type        = object({ central = string, east = string })
  default     = { central = "us-central1", east = "us-east1" }
}

variable "github_repo" {
  description = "owner/name allowed to deploy through Workload Identity Federation"
  type        = string
  default     = "rabbanisky/Wire-platform-Service"
}

variable "alert_email" {
  description = "Optional email for the Cloud Monitoring uptime alert"
  type        = string
  default     = ""
}
