variable "parent" {
  description = "Resource the policies attach to: folders/NUMBER or projects/ID. Policies are inherited by everything below it."
  type        = string
  validation {
    condition     = can(regex("^(folders/[0-9]{6,20}|projects/[a-z][a-z0-9-]{4,28}[a-z0-9])$", var.parent))
    error_message = "parent must be folders/NUMBER or projects/PROJECT_ID. Organization-level policies are deliberately not supported here."
  }
}

variable "policies" {
  description = "Which guardrails to enforce. Everything is off by default; read docs/GCP-HIERARCHY.md (impact) before turning one on."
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
  validation {
    condition     = alltrue([for l in var.policies.allowed_resource_locations : can(regex("^(in:)?[a-z0-9-]+$", l))])
    error_message = "allowed_resource_locations entries look like in:us-locations or us-central1."
  }
  validation {
    condition     = alltrue([for s in var.policies.allowed_services : can(regex("^[a-z0-9.-]+\\.googleapis\\.com$", s))])
    error_message = "allowed_services entries look like compute.googleapis.com."
  }
}
