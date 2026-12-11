# Two regional Autopilot clusters, active-active. Central is also the Gateway config cluster.
resource "google_container_cluster" "c" {
  for_each            = local.subnets
  name                = "wire-${each.key}"
  location            = each.value.region
  enable_autopilot    = true
  network             = google_compute_network.vpc.id
  subnetwork          = google_compute_subnetwork.gke[each.key].id
  deletion_protection = false

  ip_allocation_policy {
    cluster_secondary_range_name  = "pods"
    services_secondary_range_name = "services"
  }

  # Control plane locked down: no public IP endpoint. Reachable only through the DNS-based endpoint, which every call
  # must authenticate against Google IAM (container.clusters.connect); `gcloud ... get-credentials --dns-endpoint`.
  private_cluster_config {
    enable_private_nodes    = true
    enable_private_endpoint = true
  }

  # Only the VPC ranges may use any IP-based path to the control plane (there is no public IP endpoint anyway).
  master_authorized_networks_config {
    gcp_public_cidrs_access_enabled = false
    cidr_blocks {
      cidr_block   = each.value.cidr
      display_name = "wire-${each.key}-subnet"
    }
  }

  control_plane_endpoints_config {
    dns_endpoint_config {
      allow_external_traffic = true
    }
    ip_endpoints_config {
      enabled = false
    }
  }

  gateway_api_config {
    channel = "CHANNEL_STANDARD"
  }

  fleet {
    project = var.project_id
  }

  workload_identity_config {
    workload_pool = "${var.project_id}.svc.id.goog"
  }

  # Autopilot requires system monitoring and logging; Managed Prometheus is added on top.
  monitoring_config {
    enable_components = ["SYSTEM_COMPONENTS"]
    managed_prometheus { enabled = true }
  }

  logging_config {
    enable_components = ["SYSTEM_COMPONENTS", "WORKLOADS"]
  }

  release_channel { channel = "REGULAR" }

  depends_on = [google_compute_router_nat.nat]

  # GKE does not store authorized networks when the IP endpoint is disabled, so Terraform would otherwise show this
  # block as a change on every plan. The control plane is still IP-less (ip_endpoints_config.enabled = false above).
  lifecycle {
    ignore_changes = [master_authorized_networks_config]
  }
}

resource "google_gke_hub_feature" "mcs" {
  name       = "multiclusterservicediscovery"
  location   = "global"
  depends_on = [google_container_cluster.c]
}

resource "google_gke_hub_feature" "mci" {
  name     = "multiclusteringress"
  location = "global"
  spec {
    multiclusteringress {
      config_membership = "projects/${var.project_id}/locations/${var.regions.central}/memberships/wire-central"
    }
  }
  depends_on = [google_container_cluster.c]
}

# MCS importer needs this role on its identity.
resource "google_project_iam_member" "mcs_importer" {
  project    = var.project_id
  role       = "roles/compute.networkViewer"
  member     = "serviceAccount:${var.project_id}.svc.id.goog[gke-mcs/gke-mcs-importer]"
  depends_on = [google_container_cluster.c]
}
