# Organization -> folder -> project. The organization already exists (an administrator provides it). The project is
# always created under a folder, never directly under the organization.
locals {
  create_folder = var.hierarchy_mode == "create_folder"
  folder_id     = local.create_folder ? google_folder.this[0].folder_id : var.folder_id
}

# deletion_protection: the provider refuses any apply or destroy that would delete the folder.
resource "google_folder" "this" {
  count               = local.create_folder ? 1 : 0
  display_name        = var.folder_display_name
  parent              = "organizations/${var.organization_id}"
  deletion_protection = true
}

# Adopting an existing project sets its billing account through the Cloud Billing API, which has to be enabled in the
# project first (the first adoption apply failed with HTTP 403 without it).
resource "google_project_service" "cloudbilling" {
  count              = var.manage_project && var.project_exists ? 1 : 0
  project            = var.project_id
  service            = "cloudbilling.googleapis.com"
  disable_on_destroy = false
}

# deletion_policy PREVENT: the provider refuses to delete the project until this is changed in a reviewed edit.
resource "google_project" "this" {
  count               = var.manage_project ? 1 : 0
  name                = var.project_name
  project_id          = var.project_id
  folder_id           = local.folder_id
  billing_account     = var.billing_account
  auto_create_network = false
  deletion_policy     = "PREVENT"
  labels              = var.labels
  depends_on          = [google_project_service.cloudbilling]

  lifecycle {
    # Create-time setting. For a project that already exists the provider would act on a change to false by deleting
    # its default network; that is a separate, deliberate decision, not a side effect of adopting the project.
    ignore_changes = [auto_create_network]
    precondition {
      condition     = var.billing_account != ""
      error_message = "Terraform manages the project, so billing_account is required (XXXXXX-XXXXXX-XXXXXX)."
    }
  }
}
