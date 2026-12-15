# Offline tests: the google provider is mocked, so nothing is created and no credentials are needed.
#   terraform -chdir=infra/terraform/modules/hierarchy init -backend=false && terraform -chdir=... test
mock_provider "google" {}

variables {
  organization_id     = "123456789012"
  hierarchy_mode      = "existing_folder"
  folder_id           = "987654321098"
  folder_display_name = ""
  manage_project      = true
  project_id          = "example-wire-project"
  project_name        = "Example Wire Project"
  billing_account     = "AAAAAA-BBBBBB-CCCCCC"
  labels = {
    environment = "test"
    application = "wire-platform"
    owner       = "platform-team"
    cost_center = "cc-0000"
    managed_by  = "terraform"
  }
}

# TEST 1: existing organization and existing folder -> project under the supplied folder, no folder created
run "existing_folder_project_under_supplied_folder" {
  command = apply
  assert {
    condition     = google_project.this[0].folder_id == "987654321098"
    error_message = "the project must be created under the supplied folder"
  }
  assert {
    condition     = length(google_folder.this) == 0
    error_message = "existing_folder mode must not create a folder"
  }
  assert {
    condition     = google_project.this[0].org_id == null
    error_message = "the project must never be created directly under the organization"
  }
  assert {
    condition     = output.parent == "folders/987654321098"
    error_message = "the parent output must name the supplied folder"
  }
}

# TEST 2: existing organization and Terraform-managed folder -> folder under the organization, project under the folder
run "create_folder_project_under_new_folder" {
  command = apply
  variables {
    hierarchy_mode      = "create_folder"
    folder_id           = ""
    folder_display_name = "Wire Platform"
  }
  assert {
    condition     = google_folder.this[0].parent == "organizations/123456789012"
    error_message = "the folder must be created under the organization"
  }
  assert {
    condition     = google_folder.this[0].display_name == "Wire Platform"
    error_message = "the folder must use the configured display name"
  }
  # TEST 8: the project resource references the folder Terraform created
  assert {
    condition     = google_project.this[0].folder_id == google_folder.this[0].folder_id
    error_message = "the project must be created under the new folder"
  }
  assert {
    condition     = google_project.this[0].org_id == null
    error_message = "the project must never be created directly under the organization"
  }
}

# TEST 3: missing organization ID
run "empty_organization_id_fails" {
  command = plan
  variables {
    organization_id = ""
  }
  expect_failures = [var.organization_id]
}

run "non_numeric_organization_id_fails" {
  command = plan
  variables {
    organization_id = "my-org"
  }
  expect_failures = [var.organization_id]
}

# TEST 4: existing-folder mode without folder_id
run "existing_folder_without_folder_id_fails" {
  command = plan
  variables {
    folder_id = ""
  }
  expect_failures = [var.folder_id]
}

run "folder_id_with_prefix_fails" {
  command = plan
  variables {
    folder_id = "folders/987654321098"
  }
  expect_failures = [var.folder_id]
}

# TEST 5: create-folder mode together with an existing folder ID
run "create_folder_with_folder_id_fails" {
  command = plan
  variables {
    hierarchy_mode      = "create_folder"
    folder_id           = "987654321098"
    folder_display_name = "Wire Platform"
  }
  expect_failures = [var.folder_id]
}

run "create_folder_without_display_name_fails" {
  command = plan
  variables {
    hierarchy_mode = "create_folder"
    folder_id      = ""
  }
  expect_failures = [var.folder_display_name]
}

# TEST 6: invalid hierarchy mode
run "invalid_hierarchy_mode_fails" {
  command = plan
  variables {
    hierarchy_mode = "organization"
    folder_id      = ""
  }
  expect_failures = [var.hierarchy_mode]
}

run "invalid_project_id_fails" {
  command = plan
  variables {
    project_id = "Bad_Project"
  }
  expect_failures = [var.project_id]
}

run "label_with_email_fails" {
  command = plan
  variables {
    labels = {
      environment = "test"
      application = "wire-platform"
      owner       = "someone@example.com"
      cost_center = "cc-0000"
      managed_by  = "terraform"
    }
  }
  expect_failures = [var.labels]
}

run "managed_project_without_billing_fails" {
  command = plan
  variables {
    billing_account = ""
  }
  expect_failures = [google_project.this]
}

# TEST 9: accidental deletion of the project is prevented
run "project_deletion_is_prevented" {
  command = apply
  assert {
    condition     = google_project.this[0].deletion_policy == "PREVENT"
    error_message = "the project must have deletion_policy PREVENT"
  }
  assert {
    condition     = google_project.this[0].auto_create_network == false
    error_message = "the default network must not be created"
  }
}

run "created_folder_is_protected" {
  command = apply
  variables {
    hierarchy_mode      = "create_folder"
    folder_id           = ""
    folder_display_name = "Wire Platform"
  }
  assert {
    condition     = google_folder.this[0].deletion_protection == true
    error_message = "a Terraform-created folder must have deletion protection"
  }
}

run "unmanaged_project_creates_nothing" {
  command = apply
  variables {
    manage_project  = false
    billing_account = ""
  }
  assert {
    condition     = length(google_project.this) == 0 && output.project_id == "example-wire-project"
    error_message = "with manage_project = false only the project ID is passed through"
  }
}

run "adopting_an_existing_project_enables_the_billing_api_first" {
  command = apply
  variables {
    project_exists = true
  }
  assert {
    condition     = length(google_project_service.cloudbilling) == 1 && google_project_service.cloudbilling[0].service == "cloudbilling.googleapis.com"
    error_message = "adoption must enable the Cloud Billing API"
  }
}

run "creating_a_project_does_not_enable_it_early" {
  command = apply
  assert {
    condition     = length(google_project_service.cloudbilling) == 0
    error_message = "the project does not exist yet, so the API cannot be enabled before it"
  }
}
