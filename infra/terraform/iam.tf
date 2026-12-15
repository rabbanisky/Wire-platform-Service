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

# The release checks call the signed-in public API as the deployer, with a Google ID token minted for it.
resource "google_service_account_iam_member" "deployer_id_token" {
  service_account_id = google_service_account.deployer.name
  role               = "roles/iam.serviceAccountTokenCreator"
  member             = "principalSet://iam.googleapis.com/${google_iam_workload_identity_pool.github.name}/attribute.repository/${var.github_repo}"
}

resource "google_project_iam_member" "deployer" {
  for_each = toset([
    "roles/container.developer", "roles/container.clusterViewer", "roles/artifactregistry.writer", "roles/secretmanager.secretAccessor",
    "roles/compute.viewer", "roles/gkehub.viewer", "roles/monitoring.viewer", "roles/bigquery.dataViewer",
  ])
  project = var.project_id
  role    = each.value
  member  = "serviceAccount:${google_service_account.deployer.email}"
}

# Terraform manages the whole POC project; scope this down for anything beyond a POC.
resource "google_project_iam_member" "terraform" {
  project = var.project_id
  role    = "roles/owner"
  member  = "serviceAccount:${google_service_account.terraform.email}"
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
