output "enforced" {
  description = "Constraints this module enforces, for review"
  value = concat(
    local.enforced_boolean,
    var.policies.vm_external_ip_deny_all ? ["compute.vmExternalIpAccess"] : [],
    length(var.policies.allowed_resource_locations) > 0 ? ["gcp.resourceLocations"] : [],
    length(var.policies.allowed_services) > 0 ? ["gcp.restrictServiceUsage"] : [],
  )
}
