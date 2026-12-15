mock_provider "google" {}

variables {
  project_id       = "example-wire-project"
  cicd_member      = "serviceAccount:ci@example-wire-project.iam.gserviceaccount.com"
  terraform_member = "serviceAccount:tf@example-wire-project.iam.gserviceaccount.com"
  team_principals = {
    dev = ["group:dev-team@example.com"]
    ops = ["group:ops-team@example.com"]
    sre = ["group:sre-team@example.com"]
  }
  terraform_owner_during_migration = false
}

# TEST 7: separate, configurable principals with least-privilege roles
run "teams_get_their_own_roles_only" {
  command = apply
  assert {
    condition     = google_project_iam_member.team["dev|group:dev-team@example.com|roles/container.clusterViewer"].member == "group:dev-team@example.com"
    error_message = "developers must get the developer roles"
  }
  assert {
    condition     = !contains(keys(google_project_iam_member.team), "dev|group:dev-team@example.com|roles/monitoring.admin")
    error_message = "developers must not get SRE roles"
  }
  assert {
    condition     = contains(keys(google_project_iam_member.team), "sre|group:sre-team@example.com|roles/monitoring.admin")
    error_message = "SRE must get monitoring admin"
  }
  assert {
    condition     = length(distinct([for g in google_project_iam_member.team : g.member])) == 3
    error_message = "three separate principals expected"
  }
}

run "no_resource_grants_owner_or_editor" {
  command = apply
  assert {
    condition = alltrue([
      for m in concat(values(google_project_iam_member.team), values(google_project_iam_member.cicd), values(google_project_iam_member.terraform)) :
      !contains(["roles/owner", "roles/editor"], m.role)
    ])
    error_message = "no identity may hold roles/owner or roles/editor"
  }
  assert {
    condition     = length(google_project_iam_member.terraform_owner) == 0 && output.owner_granted == false
    error_message = "owner must not exist once the migration flag is off"
  }
}

run "cicd_and_terraform_identities_are_separate" {
  command = apply
  assert {
    condition     = alltrue([for m in values(google_project_iam_member.cicd) : m.member == var.cicd_member])
    error_message = "CI/CD roles belong to the CI/CD identity"
  }
  assert {
    condition     = alltrue([for m in values(google_project_iam_member.terraform) : m.member == var.terraform_member])
    error_message = "provisioning roles belong to the provisioning identity"
  }
  assert {
    condition     = !contains(keys(google_project_iam_member.cicd), "roles/container.admin") && !contains(keys(google_project_iam_member.cicd), "roles/storage.admin")
    error_message = "the deployment identity must not get provisioning roles"
  }
}

run "temporary_owner_is_explicit" {
  command = apply
  variables {
    terraform_owner_during_migration = true
  }
  assert {
    condition     = google_project_iam_member.terraform_owner[0].role == "roles/owner" && google_project_iam_member.terraform_owner[0].member == var.terraform_member
    error_message = "owner exists only for the provisioning identity, and only when asked for"
  }
}

run "folder_scope_grants_on_the_folder" {
  command = apply
  variables {
    scope     = "folder"
    folder_id = "987654321098"
  }
  assert {
    condition     = length(google_project_iam_member.team) == 0 && length(google_folder_iam_member.team) > 0
    error_message = "folder scope must grant on the folder, not the project"
  }
  assert {
    condition     = alltrue([for m in values(google_folder_iam_member.team) : m.folder == "folders/987654321098"])
    error_message = "grants must target the supplied folder"
  }
}

run "owner_in_team_roles_fails" {
  command = plan
  variables {
    team_roles = { dev = ["roles/owner"] }
  }
  expect_failures = [var.team_roles]
}

run "editor_for_cicd_fails" {
  command = plan
  variables {
    cicd_roles = ["roles/editor"]
  }
  expect_failures = [var.cicd_roles]
}

run "owner_in_terraform_roles_fails" {
  command = plan
  variables {
    terraform_roles = ["roles/owner"]
  }
  expect_failures = [var.terraform_roles]
}

run "malformed_principal_fails" {
  command = plan
  variables {
    team_principals = { sre = ["sre-team@example.com"] }
  }
  expect_failures = [var.team_principals]
}

run "folder_scope_without_folder_id_fails" {
  command = plan
  variables {
    scope = "folder"
  }
  expect_failures = [var.folder_id]
}
