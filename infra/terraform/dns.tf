# The zone (wireplatformservice-com, DNSSEC on) already exists; Terraform only adds records to it and the certificate.
locals {
  dns_project = var.dns_project != "" ? var.dns_project : var.project_id
}

data "google_dns_managed_zone" "zone" {
  name       = var.dns_zone_name
  project    = local.dns_project
  depends_on = [google_project_service.apis]
}

resource "google_dns_record_set" "app" {
  project      = local.dns_project
  managed_zone = data.google_dns_managed_zone.zone.name
  name         = "${var.hostname}."
  type         = "A"
  ttl          = 300
  rrdatas      = [google_compute_global_address.gateway.address]
}

# Google-managed certificate through Certificate Manager with DNS authorization: it validates through a CNAME in the
# zone, so it does not depend on the A record or the Gateway being up first.
resource "google_certificate_manager_dns_authorization" "app" {
  name       = "wire-app-auth"
  domain     = var.hostname
  depends_on = [google_project_service.apis]
}

resource "google_dns_record_set" "cert_auth" {
  project      = local.dns_project
  managed_zone = data.google_dns_managed_zone.zone.name
  name         = google_certificate_manager_dns_authorization.app.dns_resource_record[0].name
  type         = google_certificate_manager_dns_authorization.app.dns_resource_record[0].type
  ttl          = 300
  rrdatas      = [google_certificate_manager_dns_authorization.app.dns_resource_record[0].data]
}

resource "google_certificate_manager_certificate" "app" {
  name = "wire-app-cert"
  managed {
    domains            = [var.hostname]
    dns_authorizations = [google_certificate_manager_dns_authorization.app.id]
  }
}

resource "google_certificate_manager_certificate_map" "wire" {
  name = "wire-certmap"
}

resource "google_certificate_manager_certificate_map_entry" "app" {
  name         = "wire-app-entry"
  map          = google_certificate_manager_certificate_map.wire.name
  hostname     = var.hostname
  certificates = [google_certificate_manager_certificate.app.id]
}
