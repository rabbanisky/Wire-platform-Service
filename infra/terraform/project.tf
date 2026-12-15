locals {
  apis = [
    "container.googleapis.com", "compute.googleapis.com", "artifactregistry.googleapis.com",
    "secretmanager.googleapis.com", "pubsub.googleapis.com", "bigquery.googleapis.com",
    "iam.googleapis.com", "iamcredentials.googleapis.com", "cloudresourcemanager.googleapis.com",
    "gkehub.googleapis.com", "multiclusteringress.googleapis.com", "multiclusterservicediscovery.googleapis.com",
    "trafficdirector.googleapis.com", "dns.googleapis.com", "certificatemanager.googleapis.com", "monitoring.googleapis.com", "logging.googleapis.com",
    "binaryauthorization.googleapis.com", "sts.googleapis.com", "cloudtrace.googleapis.com", "orgpolicy.googleapis.com",
  ]
}

locals {
  manage_project = var.create_project || var.manage_existing_project
}

# Organization -> folder -> project (modules/hierarchy). The project always sits under a folder.
module "hierarchy" {
  source              = "./modules/hierarchy"
  organization_id     = var.organization_id
  hierarchy_mode      = var.hierarchy_mode
  folder_id           = var.folder_id
  folder_display_name = var.folder_display_name
  manage_project      = local.manage_project
  project_id          = var.project_id
  project_name        = var.project_name
  billing_account     = var.billing_account
  labels              = var.labels
}

# The project resource moved into the module (state-only; no effect where it was never managed).
moved {
  from = google_project.this
  to   = module.hierarchy.google_project.this
}

resource "google_project_service" "apis" {
  for_each                   = toset(local.apis)
  project                    = module.hierarchy.project_id
  service                    = each.value
  disable_on_destroy         = false
  disable_dependent_services = false
}

data "google_project" "current" {
  project_id = var.project_id
  depends_on = [google_project_service.apis]
}
