variable "organization_id" {
  description = "Numeric ID of the existing Google Cloud organization. Terraform never creates an organization."
  type        = string
  validation {
    condition     = can(regex("^[0-9]{6,15}$", var.organization_id))
    error_message = "organization_id is required and must be the numeric organization ID (gcloud organizations list), for example 123456789012."
  }
}

variable "hierarchy_mode" {
  description = "existing_folder: the project goes under folder_id. create_folder: Terraform creates a dedicated folder under the organization first."
  type        = string
  validation {
    condition     = contains(["existing_folder", "create_folder"], var.hierarchy_mode)
    error_message = "hierarchy_mode must be \"existing_folder\" or \"create_folder\"."
  }
}

variable "folder_id" {
  description = "Numeric ID of the existing folder (existing_folder mode only). Must be empty in create_folder mode."
  type        = string
  default     = ""
  validation {
    condition = (var.hierarchy_mode == "existing_folder"
      ? can(regex("^[0-9]{6,20}$", var.folder_id))
    : var.folder_id == "")
    error_message = "existing_folder mode needs folder_id (numeric, without the \"folders/\" prefix). create_folder mode must leave folder_id empty: it would be ignored and hide a configuration mistake."
  }
}

variable "folder_display_name" {
  description = "Display name of the folder Terraform creates (create_folder mode only)."
  type        = string
  default     = ""
  validation {
    condition = (var.hierarchy_mode == "create_folder"
      ? can(regex("^[A-Za-z0-9][A-Za-z0-9 _()-]{1,28}[A-Za-z0-9]$", var.folder_display_name))
    : true)
    error_message = "create_folder mode needs folder_display_name of 3 to 30 characters: letters, digits, spaces, underscore, hyphen and round brackets, starting and ending with a letter or digit."
  }
}

variable "manage_project" {
  description = "true: Terraform owns the google_project resource and keeps it under the chosen folder. An existing project must be imported first (see docs/GCP-HIERARCHY.md)."
  type        = bool
}

variable "project_id" {
  description = "Globally unique project ID"
  type        = string
  validation {
    condition     = can(regex("^[a-z][a-z0-9-]{4,28}[a-z0-9]$", var.project_id))
    error_message = "project_id must be 6 to 30 characters: lowercase letters, digits and hyphens, starting with a letter and not ending with a hyphen."
  }
}

variable "project_name" {
  description = "Human-readable project name"
  type        = string
  validation {
    condition     = can(regex("^[A-Za-z0-9][A-Za-z0-9 '\"!_()-]{2,28}[A-Za-z0-9]$", var.project_name))
    error_message = "project_name must be 4 to 30 characters: letters, digits, spaces, hyphen, underscore, quotes, exclamation mark and round brackets."
  }
}

variable "billing_account" {
  description = "Billing account ID XXXXXX-XXXXXX-XXXXXX, required while Terraform manages the project"
  type        = string
  default     = ""
  validation {
    condition     = var.billing_account == "" || can(regex("^[0-9A-F]{6}-[0-9A-F]{6}-[0-9A-F]{6}$", var.billing_account))
    error_message = "billing_account must look like XXXXXX-XXXXXX-XXXXXX (capital hexadecimal)."
  }
}

variable "labels" {
  description = "Project labels"
  type = object({
    environment = string
    application = string
    owner       = string
    cost_center = string
    managed_by  = string
  })
  validation {
    condition     = alltrue([for v in values(var.labels) : can(regex("^[a-z0-9_-]{1,63}$", v))])
    error_message = "Every label value (environment, application, owner, cost_center, managed_by) must be 1 to 63 characters of lowercase letters, digits, underscore or hyphen. Use a team name, not an email address."
  }
}

variable "project_exists" {
  description = "true when the project already exists (adoption): the Cloud Billing API is enabled first, because setting the billing account of an existing project calls it."
  type        = bool
  default     = false
}
