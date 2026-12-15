terraform {
  required_version = ">= 1.9"
  required_providers {
    google = { source = "hashicorp/google", version = "~> 6.0" }
    random = { source = "hashicorp/random", version = "~> 3.6" }
  }
  # State lives in a GCS bucket created by scripts/bootstrap-gcp.sh (bucket name passed with -backend-config).
  backend "gcs" {
    prefix = "wire-platform/infra"
  }
}

provider "google" {
  project = var.project_id
  region  = var.regions.central
}
