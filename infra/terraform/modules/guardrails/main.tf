# Organization Policy v2 on a folder or project. Needs roles/orgpolicy.policyAdmin on that parent.
# Nothing is created unless a policy is switched on in var.policies.
locals {
  boolean_constraints = {
    "iam.disableServiceAccountKeyCreation" = var.policies.disable_sa_key_creation
    "iam.disableServiceAccountKeyUpload"   = var.policies.disable_sa_key_upload
    "storage.uniformBucketLevelAccess"     = var.policies.uniform_bucket_level_access
    "storage.publicAccessPrevention"       = var.policies.public_access_prevention
  }
  enforced_boolean = [for c, on in local.boolean_constraints : c if on]
}

resource "google_org_policy_policy" "boolean" {
  for_each = toset(local.enforced_boolean)
  name     = "${var.parent}/policies/${each.value}"
  parent   = var.parent
  spec {
    rules {
      enforce = "TRUE"
    }
  }
}

resource "google_org_policy_policy" "no_external_ip" {
  count  = var.policies.vm_external_ip_deny_all ? 1 : 0
  name   = "${var.parent}/policies/compute.vmExternalIpAccess"
  parent = var.parent
  spec {
    rules {
      deny_all = "TRUE"
    }
  }
}

resource "google_org_policy_policy" "locations" {
  count  = length(var.policies.allowed_resource_locations) > 0 ? 1 : 0
  name   = "${var.parent}/policies/gcp.resourceLocations"
  parent = var.parent
  spec {
    rules {
      values {
        allowed_values = var.policies.allowed_resource_locations
      }
    }
  }
}

resource "google_org_policy_policy" "services" {
  count  = length(var.policies.allowed_services) > 0 ? 1 : 0
  name   = "${var.parent}/policies/gcp.restrictServiceUsage"
  parent = var.parent
  spec {
    rules {
      values {
        allowed_values = var.policies.allowed_services
      }
    }
  }
}
