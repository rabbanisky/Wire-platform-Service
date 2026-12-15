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
    port         = 443
    use_ssl      = true
    validate_ssl = true
  }
  monitored_resource {
    type   = "uptime_url"
    labels = { project_id = var.project_id, host = var.hostname }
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

  documentation {
    content   = "The public readiness check is failing. Runbook: ${local.runbooks}#wire-app-1-unreachable"
    mime_type = "text/markdown"
  }

  lifecycle {
    precondition {
      condition     = var.alert_email != ""
      error_message = "alert_email is empty: alerts would notify no one. Set the ALERT_EMAIL repository secret (or alert_email in tfvars)."
    }
  }
}

# ---------------------------------------------------------------- symptom and component alerts
# Rules live in Prometheus format so CI can test them; each becomes one PromQL alert policy.
locals {
  runbooks   = "https://github.com/${var.github_repo}/blob/main/docs/RUNBOOKS.md"
  rules_file = yamldecode(file("${path.module}/../../deploy/monitoring/rules/wire-alerts.yaml"))
  alerts = merge([
    for g in local.rules_file.groups : { for r in g.rules : r.alert => merge(r, { group = g.name, interval = g.interval }) }
  ]...)
}

resource "google_monitoring_alert_policy" "rules" {
  for_each     = local.alerts
  display_name = "wire: ${each.key}"
  combiner     = "OR"
  severity     = upper(each.value.labels.severity)

  conditions {
    display_name = each.key
    condition_prometheus_query_language {
      query               = each.value.expr
      duration            = each.value.for
      evaluation_interval = each.value.interval
      alert_rule          = each.key
      rule_group          = each.value.group
      # several series only exist once something has happened (for example a FAILED wire)
      disable_metric_validation = true
    }
  }

  documentation {
    subject   = "wire ${each.value.labels.severity}: ${each.value.annotations.summary}"
    mime_type = "text/markdown"
    content   = <<-EOT
      ${each.value.annotations.description}

      **Impact:** ${each.value.annotations.impact}

      **First check:** ${each.value.annotations.investigation}

      **Runbook:** ${each.value.annotations.runbook_url}
    EOT
  }

  notification_channels = google_monitoring_notification_channel.email[*].id
  depends_on            = [google_project_service.apis]

  lifecycle {
    precondition {
      condition     = var.alert_email != ""
      error_message = "alert_email is empty: alerts would notify no one. Set the ALERT_EMAIL repository secret (or alert_email in tfvars)."
    }
  }
}
