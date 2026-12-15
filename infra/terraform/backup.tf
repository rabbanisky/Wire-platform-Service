# ---------------------------------------------------------------- MongoDB backups (logical dumps in Cloud Storage)
# A CronJob (deploy/k8s/mongo-backup.yaml.tmpl) writes a mongodump archive here every few hours. The bucket is in the
# US multi-region, so it survives the loss of either GKE region. Pods write with Workload Identity: no keys.
variable "backup_retention_days" {
  description = "Days a backup is kept before it expires"
  type        = number
  default     = 35
}

resource "google_storage_bucket" "backups" {
  name                        = "${var.project_id}-wire-backups"
  location                    = "US"
  uniform_bucket_level_access = true
  public_access_prevention    = "enforced"
  force_destroy               = false

  # a deleted or overwritten backup stays recoverable for a week
  versioning {
    enabled = true
  }
  lifecycle_rule {
    condition {
      age        = var.backup_retention_days
      with_state = "LIVE"
    }
    action {
      type = "Delete"
    }
  }
  lifecycle_rule {
    condition {
      days_since_noncurrent_time = 7
      with_state                 = "ARCHIVED"
    }
    action {
      type = "Delete"
    }
  }
  depends_on = [google_project_service.apis]
}

locals {
  wire_pool = "principal://iam.googleapis.com/projects/${data.google_project.current.number}/locations/global/workloadIdentityPools/${var.project_id}.svc.id.goog/subject/ns/wire/sa"
}

# The backup job can add objects but not read or delete them, so a compromised pod cannot erase the backups.
resource "google_storage_bucket_iam_member" "backup_writer" {
  bucket     = google_storage_bucket.backups.name
  role       = "roles/storage.objectCreator"
  member     = "${local.wire_pool}/mongo-backup"
  depends_on = [google_container_cluster.c]
}

# The restore test reads backups into a scratch MongoDB; it cannot change them.
resource "google_storage_bucket_iam_member" "restore_reader" {
  bucket     = google_storage_bucket.backups.name
  role       = "roles/storage.objectViewer"
  member     = "${local.wire_pool}/mongo-restore-test"
  depends_on = [google_container_cluster.c]
}

output "backup_bucket" {
  value = google_storage_bucket.backups.name
}
