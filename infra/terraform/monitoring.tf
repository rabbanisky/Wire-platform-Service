resource "google_monitoring_notification_channel" "email" {
  count        = var.alert_email == "" ? 0 : 1
  display_name = "wire-alerts"
  type         = "email"
  labels       = { email_address = var.alert_email }
}

# Black-box check of the public entry point through the Gateway IP.
resource "google_monitoring_uptime_check_config" "app1" {
  display_name = "wire-app1-readiness"
  timeout      = "10s"
  period       = "60s"
  http_check {
    path         = "/actuator/health/readiness"
    port         = 80
    use_ssl      = false
    validate_ssl = false
  }
  monitored_resource {
    type   = "uptime_url"
    labels = { project_id = var.project_id, host = google_compute_global_address.gateway.address }
  }
}

resource "google_monitoring_alert_policy" "uptime" {
  display_name = "wire: App 1 unreachable"
  combiner     = "OR"
  conditions {
    display_name = "uptime check failing"
    condition_threshold {
      filter          = "metric.type=\"monitoring.googleapis.com/uptime_check/check_passed\" AND metric.label.check_id=\"${google_monitoring_uptime_check_config.app1.uptime_check_id}\" AND resource.type=\"uptime_url\""
      comparison      = "COMPARISON_GT"
      threshold_value = 1
      duration        = "120s"
      aggregations {
        alignment_period     = "60s"
        per_series_aligner   = "ALIGN_NEXT_OLDER"
        cross_series_reducer = "REDUCE_COUNT_FALSE"
        group_by_fields      = ["resource.label.*"]
      }
    }
  }
  notification_channels = google_monitoring_notification_channel.email[*].id
}
