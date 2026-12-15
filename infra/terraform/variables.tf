variable "project_id" {
  type    = string
  default = "wireplatformservice"
}

variable "create_project" {
  description = "true: Terraform creates the project (needs billing_account and org_id or folder_id). false: the project already exists."
  type        = bool
  default     = false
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
  description = "Recipient of all monitoring alerts (required: apply fails while empty)"
  type        = string
  default     = ""
}

variable "hostname" {
  description = "Public name of the application (an A record to the Gateway IP is created in the Cloud DNS zone)"
  type        = string
  default     = "app.wireplatformservice.com"
}

variable "dns_zone_name" {
  description = "Existing Cloud DNS managed zone for the domain"
  type        = string
  default     = "wireplatformservice-com"
}

variable "dns_project" {
  description = "Project that owns the Cloud DNS zone (empty = project_id)"
  type        = string
  default     = ""
}
