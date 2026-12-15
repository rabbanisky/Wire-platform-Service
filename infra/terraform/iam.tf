# ---------------------------------------------------------------- GitHub Actions -> GCP (no keys: Workload Identity Federation)
resource "google_iam_workload_identity_pool" "github" {
  workload_identity_pool_id = "github"
  display_name              = "GitHub Actions"
  depends_on                = [google_project_service.apis]
}

resource "google_iam_workload_identity_pool_provider" "github" {
  workload_identity_pool_id          = google_iam_workload_identity_pool.github.workload_identity_pool_id
  workload_identity_pool_provider_id = "github"
  attribute_mapping = {
    "google.subject"       = "assertion.sub"
    "attribute.repository" = "assertion.repository"
    "attribute.ref"        = "assertion.ref"
  }
  # Only this repository can exchange a token.
  attribute_condition = "assertion.repository == '${var.github_repo}'"
  oidc {
    issuer_uri = "https://token.actions.githubusercontent.com"
  }
}

resource "google_service_account" "deployer" {
  account_id   = "wire-deployer"
  display_name = "CI/CD deploys (build, push, kubectl)"
  depends_on   = [google_project_service.apis]
}

resource "google_service_account" "terraform" {
  account_id   = "wire-terraform"
  display_name = "CI terraform plan/apply"
  depends_on   = [google_project_service.apis]
}

resource "google_service_account_iam_member" "deployer_wif" {
  service_account_id = google_service_account.deployer.name
  role               = "roles/iam.workloadIdentityUser"
  member             = "principalSet://iam.googleapis.com/${google_iam_workload_identity_pool.github.name}/attribute.repository/${var.github_repo}"
}

# Terraform runs only from the main branch of this repository (the provider already restricts the repository).
# Matched on the verified `ref` attribute, not on the subject: this repo uses GitHub's immutable subject claims
# (repo:owner@id/name@id:...), so a name-based subject would never match.
resource "google_service_account_iam_member" "terraform_wif" {
  service_account_id = google_service_account.terraform.name
  role               = "roles/iam.workloadIdentityUser"
  member             = "principalSet://iam.googleapis.com/${google_iam_workload_identity_pool.github.name}/attribute.ref/refs/heads/main"
}

# Project and folder IAM (modules/project-iam): separate, configurable principals with predefined roles.
module "project_iam" {
  source                           = "./modules/project-iam"
  project_id                       = module.hierarchy.project_id
  scope                            = var.iam_scope
  folder_id                        = module.hierarchy.folder_id
  team_principals                  = var.team_principals
  cicd_member                      = "serviceAccount:${google_service_account.deployer.email}"
  terraform_member                 = "serviceAccount:${google_service_account.terraform.email}"
  terraform_owner_during_migration = var.terraform_owner_during_migration
}

# State moves only: the deployer's eight grants keep their identity inside the module.
moved {
  from = google_project_iam_member.deployer["roles/container.developer"]
  to   = module.project_iam.google_project_iam_member.cicd["roles/container.developer"]
}

moved {
  from = google_project_iam_member.deployer["roles/container.clusterViewer"]
  to   = module.project_iam.google_project_iam_member.cicd["roles/container.clusterViewer"]
}

moved {
  from = google_project_iam_member.deployer["roles/artifactregistry.writer"]
  to   = module.project_iam.google_project_iam_member.cicd["roles/artifactregistry.writer"]
}

moved {
  from = google_project_iam_member.deployer["roles/secretmanager.secretAccessor"]
  to   = module.project_iam.google_project_iam_member.cicd["roles/secretmanager.secretAccessor"]
}

moved {
  from = google_project_iam_member.deployer["roles/compute.viewer"]
  to   = module.project_iam.google_project_iam_member.cicd["roles/compute.viewer"]
}

moved {
  from = google_project_iam_member.deployer["roles/gkehub.viewer"]
  to   = module.project_iam.google_project_iam_member.cicd["roles/gkehub.viewer"]
}

moved {
  from = google_project_iam_member.deployer["roles/monitoring.viewer"]
  to   = module.project_iam.google_project_iam_member.cicd["roles/monitoring.viewer"]
}

moved {
  from = google_project_iam_member.deployer["roles/bigquery.dataViewer"]
  to   = module.project_iam.google_project_iam_member.cicd["roles/bigquery.dataViewer"]
}

moved {
  from = google_project_iam_member.terraform
  to   = module.project_iam.google_project_iam_member.terraform_owner[0]
}

# Organization policies for the platform (all off unless guardrail_policies switches them on).
locals {
  guardrails_scope  = var.guardrails_scope == "auto" ? (module.hierarchy.folder_created ? "folder" : "project") : var.guardrails_scope
  guardrails_parent = local.guardrails_scope == "folder" ? module.hierarchy.parent : "projects/${module.hierarchy.project_id}"
}

module "guardrails" {
  source   = "./modules/guardrails"
  parent   = local.guardrails_parent
  policies = var.guardrail_policies
}

# ---------------------------------------------------------------- pods -> GCP (Workload Identity, no keys)
resource "google_pubsub_topic_iam_member" "publisher" {
  topic  = google_pubsub_topic.ledger.name
  role   = "roles/pubsub.publisher"
  member = "principal://iam.googleapis.com/projects/${data.google_project.current.number}/locations/global/workloadIdentityPools/${var.project_id}.svc.id.goog/subject/ns/wire/sa/ledger-analytics-publisher"
  # the workload identity pool (PROJECT.svc.id.goog) only exists once a cluster does
  depends_on = [google_container_cluster.c]
}

resource "google_project_iam_member" "otel_metrics" {
  project = var.project_id
  role    = "roles/monitoring.metricWriter"
  member  = "principal://iam.googleapis.com/projects/${data.google_project.current.number}/locations/global/workloadIdentityPools/${var.project_id}.svc.id.goog/subject/ns/wire/sa/otel-collector"
  # the workload identity pool (PROJECT.svc.id.goog) only exists once a cluster does
  depends_on = [google_container_cluster.c]
}
