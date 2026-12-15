# IAM member resources only (additive): they never remove access granted elsewhere, so they cannot fight with
# organization or folder policy, or with grants made by other tools. Roles are predefined; nothing here grants
# roles/editor, and roles/owner exists only behind terraform_owner_during_migration.
locals {
  on_project = var.scope == "project"
  team_grants = {
    for g in flatten([
      for team, principals in var.team_principals : [
        for p in principals : [
          for r in lookup(var.team_roles, team, []) : { key = "${team}|${p}|${r}", member = p, role = r }
        ]
      ]
    ]) : g.key => g
  }
}

resource "google_project_iam_member" "team" {
  for_each = local.on_project ? local.team_grants : {}
  project  = var.project_id
  role     = each.value.role
  member   = each.value.member
}

resource "google_folder_iam_member" "team" {
  for_each = local.on_project ? {} : local.team_grants
  folder   = "folders/${var.folder_id}"
  role     = each.value.role
  member   = each.value.member
}

resource "google_project_iam_member" "cicd" {
  for_each = toset(var.cicd_roles)
  project  = var.project_id
  role     = each.value
  member   = var.cicd_member
}

resource "google_project_iam_member" "terraform" {
  for_each = toset(var.terraform_roles)
  project  = var.project_id
  role     = each.value
  member   = var.terraform_member
}

resource "google_project_iam_member" "terraform_owner" {
  count   = var.terraform_owner_during_migration ? 1 : 0
  project = var.project_id
  role    = "roles/owner"
  member  = var.terraform_member
}
