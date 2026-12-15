variable "project_id" {
  type = string
}

variable "scope" {
  description = "project: grant on the project. folder: grant on the folder so every project in it inherits (use only for a folder dedicated to this platform)."
  type        = string
  default     = "project"
  validation {
    condition     = contains(["project", "folder"], var.scope)
    error_message = "scope must be \"project\" or \"folder\"."
  }
}

variable "folder_id" {
  description = "Numeric folder ID, needed when scope = folder"
  type        = string
  default     = ""
  validation {
    condition     = var.scope != "folder" || can(regex("^[0-9]{6,20}$", var.folder_id))
    error_message = "scope = folder needs folder_id (numeric)."
  }
}

variable "team_principals" {
  description = "IAM principals per team, each as group:..., user:... or serviceAccount:... Prefer groups. Empty lists grant nothing."
  type = object({
    dev = optional(list(string), [])
    ops = optional(list(string), [])
    sre = optional(list(string), [])
  })
  default = {}
  validation {
    condition     = alltrue([for p in concat(var.team_principals.dev, var.team_principals.ops, var.team_principals.sre) : can(regex("^(group|user|serviceAccount):[^ ]+$", p))])
    error_message = "Every principal must start with group:, user: or serviceAccount: (for example group:sre-team@example.com)."
  }
}

variable "team_roles" {
  description = "Predefined roles per team. Read access for developers, day-to-day operation for operations, observability and cluster work for SRE."
  type        = map(list(string))
  default = {
    dev = ["roles/container.clusterViewer", "roles/logging.viewer", "roles/monitoring.viewer", "roles/artifactregistry.reader", "roles/bigquery.dataViewer"]
    ops = ["roles/container.developer", "roles/logging.viewer", "roles/monitoring.editor", "roles/artifactregistry.reader", "roles/compute.viewer"]
    sre = ["roles/container.developer", "roles/logging.viewer", "roles/monitoring.admin", "roles/compute.viewer", "roles/gkehub.viewer", "roles/secretmanager.viewer"]
  }
  validation {
    condition     = alltrue([for r in flatten(values(var.team_roles)) : !contains(["roles/owner", "roles/editor"], r)])
    error_message = "team_roles must not contain roles/owner or roles/editor."
  }
  validation {
    condition     = alltrue([for t in keys(var.team_roles) : contains(["dev", "ops", "sre"], t)])
    error_message = "team_roles keys must be dev, ops and sre."
  }
}

variable "cicd_member" {
  description = "Deployment identity, as serviceAccount:EMAIL"
  type        = string
  validation {
    condition     = can(regex("^serviceAccount:[^ ]+$", var.cicd_member))
    error_message = "cicd_member must be serviceAccount:EMAIL."
  }
}

variable "cicd_roles" {
  description = "Only what a deployment needs: build, push, deploy to the clusters, read secrets and monitoring."
  type        = list(string)
  default = [
    "roles/container.developer", "roles/container.clusterViewer", "roles/artifactregistry.writer", "roles/secretmanager.secretAccessor",
    "roles/compute.viewer", "roles/gkehub.viewer", "roles/monitoring.viewer", "roles/bigquery.dataViewer",
  ]
  validation {
    condition     = alltrue([for r in var.cicd_roles : !contains(["roles/owner", "roles/editor"], r)])
    error_message = "cicd_roles must not contain roles/owner or roles/editor."
  }
}

variable "terraform_member" {
  description = "Provisioning identity, as serviceAccount:EMAIL"
  type        = string
  validation {
    condition     = can(regex("^serviceAccount:[^ ]+$", var.terraform_member))
    error_message = "terraform_member must be serviceAccount:EMAIL."
  }
}

variable "terraform_roles" {
  description = "Predefined roles the provisioning identity needs for the resources in infra/terraform. It can still grant IAM (projectIamAdmin), so protect the identity and restrict who can run it (main branch only)."
  type        = list(string)
  default = [
    "roles/serviceusage.serviceUsageAdmin", "roles/resourcemanager.projectIamAdmin", "roles/iam.serviceAccountAdmin",
    "roles/iam.workloadIdentityPoolAdmin", "roles/container.admin", "roles/gkehub.admin", "roles/compute.admin",
    "roles/compute.networkAdmin", "roles/dns.admin", "roles/certificatemanager.owner", "roles/secretmanager.admin",
    "roles/artifactregistry.admin", "roles/pubsub.admin", "roles/bigquery.admin", "roles/storage.admin",
    "roles/monitoring.admin", "roles/logging.admin", "roles/iam.serviceAccountUser", "roles/binaryauthorization.policyEditor",
  ]
  validation {
    condition     = alltrue([for r in var.terraform_roles : !contains(["roles/owner", "roles/editor"], r)])
    error_message = "terraform_roles must not contain roles/owner or roles/editor. Use terraform_owner_during_migration for the temporary exception."
  }
}

variable "terraform_owner_during_migration" {
  description = "TEMPORARY. true keeps roles/owner on the provisioning identity (what the project had before this module) while terraform_roles is proven in a real apply. Set it to false afterwards."
  type        = bool
  default     = true
}
