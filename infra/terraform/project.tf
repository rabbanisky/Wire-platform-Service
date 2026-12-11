locals {
  apis = [
    "container.googleapis.com", "compute.googleapis.com", "artifactregistry.googleapis.com",
    "secretmanager.googleapis.com", "pubsub.googleapis.com", "bigquery.googleapis.com",
    "iam.googleapis.com", "iamcredentials.googleapis.com", "cloudresourcemanager.googleapis.com",
    "gkehub.googleapis.com", "multiclusteringress.googleapis.com", "multiclusterservicediscovery.googleapis.com",
    "trafficdirector.googleapis.com", "dns.googleapis.com", "certificatemanager.googleapis.com", "monitoring.googleapis.com", "logging.googleapis.com",
    "binaryauthorization.googleapis.com", "sts.googleapis.com", "cloudtrace.googleapis.com",
  ]
}

resource "google_project" "this" {
  count               = var.create_project ? 1 : 0
  auto_create_network = false
  name                = var.project_id
  project_id          = var.project_id
  billing_account     = var.billing_account
  org_id              = var.folder_id == "" && var.org_id != "" ? var.org_id : null
  folder_id           = var.folder_id != "" ? var.folder_id : null

  lifecycle {
    precondition {
      condition     = var.billing_account != ""
      error_message = "create_project = true needs billing_account (org_id / folder_id are optional: leave both empty for an account without an organization)."
    }
  }
}

resource "google_project_service" "apis" {
  for_each                   = toset(local.apis)
  project                    = var.project_id
  service                    = each.value
  disable_on_destroy         = false
  disable_dependent_services = false
  depends_on                 = [google_project.this]
}

data "google_project" "current" {
  project_id = var.project_id
  depends_on = [google_project_service.apis]
}
