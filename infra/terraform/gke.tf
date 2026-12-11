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

  private_cluster_config {
    enable_private_nodes    = true
    enable_private_endpoint = false
  }

  # Public control-plane endpoint so GitHub-hosted runners can deploy; access is IAM-gated.
  master_authorized_networks_config {
    cidr_blocks {
      cidr_block   = "0.0.0.0/0"
      display_name = "ci-and-admin (IAM protected)"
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

  monitoring_config {
    managed_prometheus { enabled = true }
  }

  release_channel { channel = "REGULAR" }

  depends_on = [google_compute_router_nat.nat]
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
