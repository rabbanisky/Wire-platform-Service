resource "google_artifact_registry_repository" "wire" {
  location      = "us"
  repository_id = "wire"
  format        = "DOCKER"
  description   = "Service images (signed with cosign in CI)"
  depends_on    = [google_project_service.apis]
}

# ---------------------------------------------------------------- analytics: Pub/Sub -> BigQuery
resource "google_pubsub_topic" "ledger" {
  name       = "wire-ledger-events"
  depends_on = [google_project_service.apis]
}

resource "google_pubsub_topic" "dead_letter" {
  name = "wire-ledger-events-dlq"
}

resource "google_bigquery_dataset" "analytics" {
  dataset_id    = "wire_analytics"
  location      = "US"
  friendly_name = "Wire platform analytics"
  depends_on    = [google_project_service.apis]
}

resource "google_bigquery_table" "ledger" {
  dataset_id          = google_bigquery_dataset.analytics.dataset_id
  table_id            = "clearance_ledger"
  deletion_protection = false
  time_partitioning {
    type  = "DAY"
    field = "processed_at"
  }
  clustering = ["customer_id", "status"]
  schema     = file("${path.module}/../bigquery/clearance_ledger.schema.json")
}

# Latest row per transaction: Pub/Sub is at-least-once, so analysts query this view.
resource "google_bigquery_table" "ledger_dedup" {
  dataset_id          = google_bigquery_dataset.analytics.dataset_id
  table_id            = "clearance_ledger_dedup"
  deletion_protection = false
  view {
    use_legacy_sql = false
    # single-line string: a heredoc would carry Windows CRLF line endings into BigQuery and cause a permanent diff
    query = "SELECT * EXCEPT (rn) FROM (SELECT *, ROW_NUMBER() OVER (PARTITION BY transaction_id ORDER BY published_at DESC) AS rn FROM `${var.project_id}.wire_analytics.clearance_ledger`) WHERE rn = 1"
  }
  depends_on = [google_bigquery_table.ledger]
}

# Pub/Sub's service agent writes to BigQuery.
resource "google_bigquery_dataset_iam_member" "pubsub_writer" {
  dataset_id = google_bigquery_dataset.analytics.dataset_id
  role       = "roles/bigquery.dataEditor"
  member     = "serviceAccount:service-${data.google_project.current.number}@gcp-sa-pubsub.iam.gserviceaccount.com"
}

resource "google_pubsub_topic_iam_member" "dlq_publisher" {
  topic  = google_pubsub_topic.dead_letter.name
  role   = "roles/pubsub.publisher"
  member = "serviceAccount:service-${data.google_project.current.number}@gcp-sa-pubsub.iam.gserviceaccount.com"
}

# Dead-lettering also needs the Pub/Sub agent to acknowledge on the source subscription.
resource "google_pubsub_subscription_iam_member" "dlq_subscriber" {
  subscription = google_pubsub_subscription.to_bigquery.name
  role         = "roles/pubsub.subscriber"
  member       = "serviceAccount:service-${data.google_project.current.number}@gcp-sa-pubsub.iam.gserviceaccount.com"
}

# A topic with no subscription discards its messages: keep dead letters for a week so they can be replayed.
resource "google_pubsub_subscription" "dead_letter" {
  name                       = "wire-ledger-events-dlq-hold"
  topic                      = google_pubsub_topic.dead_letter.id
  message_retention_duration = "604800s"

  expiration_policy {
    ttl = "" # never expire
  }
}

resource "google_pubsub_subscription" "to_bigquery" {
  name  = "wire-ledger-to-bigquery"
  topic = google_pubsub_topic.ledger.id

  bigquery_config {
    table               = "${var.project_id}.${google_bigquery_dataset.analytics.dataset_id}.${google_bigquery_table.ledger.table_id}"
    use_table_schema    = true
    drop_unknown_fields = true
  }

  dead_letter_policy {
    dead_letter_topic     = google_pubsub_topic.dead_letter.id
    max_delivery_attempts = 10
  }

  depends_on = [google_bigquery_dataset_iam_member.pubsub_writer]
}

# ---------------------------------------------------------------- secrets (generated; consumed by the deploy job)
resource "random_password" "shared_secret" {
  length  = 48
  special = false
}

resource "random_password" "mongo_root" {
  length  = 32
  special = false
}

resource "random_password" "mongo_app" {
  length  = 32
  special = false
}

resource "random_password" "mongo_backup" {
  length  = 32
  special = false
}

resource "random_password" "mongo_keyfile" {
  length  = 756
  special = false
}

locals {
  secrets = {
    "wire-shared-secret" = random_password.shared_secret.result
    "wire-mongo-root"    = random_password.mongo_root.result
    "wire-mongo-app"     = random_password.mongo_app.result
    "wire-mongo-backup"  = random_password.mongo_backup.result
    "wire-mongo-keyfile" = random_password.mongo_keyfile.result
  }
}

resource "google_secret_manager_secret" "s" {
  for_each  = local.secrets
  secret_id = each.key
  replication {
    auto {}
  }
  depends_on = [google_project_service.apis]
}

resource "google_secret_manager_secret_version" "v" {
  for_each    = local.secrets
  secret      = google_secret_manager_secret.s[each.key].id
  secret_data = each.value
}

# Grafana Cloud credentials are added by hand (gcloud secrets versions add); only the containers are created here.
resource "google_secret_manager_secret" "grafana" {
  for_each  = toset(["grafana-cloud-otlp-endpoint", "grafana-cloud-instance-id", "grafana-cloud-token"])
  secret_id = each.key
  replication {
    auto {}
  }
  depends_on = [google_project_service.apis]
}
