mock_provider "google" {}

variables {
  parent = "folders/987654321098"
}

run "nothing_is_enforced_by_default" {
  command = apply
  assert {
    condition     = length(output.enforced) == 0
    error_message = "no policy may be created unless it is switched on"
  }
}

run "selected_policies_attach_to_the_parent" {
  command = apply
  variables {
    policies = {
      vm_external_ip_deny_all    = true
      disable_sa_key_creation    = true
      public_access_prevention   = true
      allowed_resource_locations = ["in:us-locations"]
    }
  }
  assert {
    condition     = sort(output.enforced) == sort(["compute.vmExternalIpAccess", "iam.disableServiceAccountKeyCreation", "storage.publicAccessPrevention", "gcp.resourceLocations"])
    error_message = "exactly the selected constraints must be enforced"
  }
  assert {
    condition     = google_org_policy_policy.boolean["iam.disableServiceAccountKeyCreation"].parent == "folders/987654321098"
    error_message = "policies attach to the supplied parent"
  }
  assert {
    condition     = google_org_policy_policy.no_external_ip[0].name == "folders/987654321098/policies/compute.vmExternalIpAccess"
    error_message = "policy name must follow the parent"
  }
}

run "project_parent_is_accepted" {
  command = apply
  variables {
    parent   = "projects/example-wire-project"
    policies = { uniform_bucket_level_access = true }
  }
  assert {
    condition     = length(google_org_policy_policy.boolean) == 1
    error_message = "one policy expected"
  }
}

run "organization_parent_is_refused" {
  command = plan
  variables {
    parent = "organizations/123456789012"
  }
  expect_failures = [var.parent]
}

run "bad_service_name_is_refused" {
  command = plan
  variables {
    policies = { allowed_services = ["compute"] }
  }
  expect_failures = [var.policies]
}
