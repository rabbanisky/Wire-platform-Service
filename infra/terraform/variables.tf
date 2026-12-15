variable "project_id" {
  type    = string
  default = "wireplatformservice"
}

variable "organization_id" {
  description = "Numeric ID of the existing Google Cloud organization (gcloud organizations list). Required: Terraform never creates an organization and never creates a project outside the organization."
  type        = string
}

variable "hierarchy_mode" {
  description = "existing_folder: the project goes under folder_id. create_folder: Terraform creates a dedicated folder under the organization and puts the project in it."
  type        = string
}

variable "folder_id" {
  description = "Numeric ID of the existing folder (existing_folder mode only; leave empty in create_folder mode)"
  type        = string
  default     = ""
}

variable "folder_display_name" {
  description = "Name of the folder Terraform creates (create_folder mode only)"
  type        = string
  default     = ""
}

variable "create_project" {
  description = "true: Terraform creates a new project under the folder (needs billing_account). false: the project already exists."
  type        = bool
  default     = false
}

variable "manage_existing_project" {
  description = "true: Terraform also manages a project that already exists, and keeps it under the folder. Import it first and move it with gcloud (docs/GCP-HIERARCHY.md). Leave false until then."
  type        = bool
  default     = false
}

variable "project_name" {
  description = "Human-readable project name"
  type        = string
  default     = "Wire Platform Service"
}

variable "billing_account" {
  description = "Billing account id XXXXXX-XXXXXX-XXXXXX (required while Terraform manages the project)"
  type        = string
  default     = ""
}

variable "labels" {
  description = "Project labels. environment, owner and cost_center have no default: they describe your organization."
  type = object({
    environment = string
    application = optional(string, "wire-platform")
    owner       = string
    cost_center = string
    managed_by  = optional(string, "terraform")
  })
}

variable "iam_scope" {
  description = "project: team grants apply to the project only. folder: they apply to the folder (inherited by every project in it); use only for a folder dedicated to this platform."
  type        = string
  default     = "project"
}

variable "team_principals" {
  description = "Principals per team (group:..., user:..., serviceAccount:...). Empty grants nothing."
  type = object({
    dev = optional(list(string), [])
    ops = optional(list(string), [])
    sre = optional(list(string), [])
  })
  default = {}
}

variable "terraform_owner_during_migration" {
  description = "TEMPORARY: keep roles/owner on the Terraform service account until its least-privilege roles are proven in a real apply. Set false afterwards."
  type        = bool
  default     = true
}

variable "guardrail_policies" {
  description = "Organization policies to enforce (all off by default). See docs/GCP-HIERARCHY.md for the impact of each before enabling."
  type = object({
    vm_external_ip_deny_all     = optional(bool, false)
    disable_sa_key_creation     = optional(bool, false)
    disable_sa_key_upload       = optional(bool, false)
    uniform_bucket_level_access = optional(bool, false)
    public_access_prevention    = optional(bool, false)
    allowed_resource_locations  = optional(list(string), [])
    allowed_services            = optional(list(string), [])
  })
  default = {}
}

variable "guardrails_scope" {
  description = "Where guardrail policies attach: folder, project, or auto (folder when Terraform created the folder, otherwise project, so a shared existing folder is not affected)."
  type        = string
  default     = "auto"
  validation {
    condition     = contains(["auto", "folder", "project"], var.guardrails_scope)
    error_message = "guardrails_scope must be auto, folder or project."
  }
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
