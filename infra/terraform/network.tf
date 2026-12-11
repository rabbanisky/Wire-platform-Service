# One VPC, one subnet per region. Pod and service ranges are secondary ranges so pods are routable inside the VPC,
# which is what lets the MongoDB members in the two clusters reach each other.
resource "google_compute_network" "vpc" {
  name                    = "wire-vpc"
  auto_create_subnetworks = false
  depends_on              = [google_project_service.apis]
}

locals {
  subnets = {
    central = { region = var.regions.central, cidr = "10.10.0.0/20", pods = "10.20.0.0/16", svc = "10.30.0.0/20" }
    east    = { region = var.regions.east, cidr = "10.11.0.0/20", pods = "10.21.0.0/16", svc = "10.31.0.0/20" }
  }
}

resource "google_compute_subnetwork" "gke" {
  for_each                 = local.subnets
  name                     = "wire-${each.key}"
  region                   = each.value.region
  network                  = google_compute_network.vpc.id
  ip_cidr_range            = each.value.cidr
  private_ip_google_access = true

  secondary_ip_range {
    range_name    = "pods"
    ip_cidr_range = each.value.pods
  }
  secondary_ip_range {
    range_name    = "services"
    ip_cidr_range = each.value.svc
  }
}

# Egress for private nodes (image pulls from Docker Hub for mongo, Grafana Cloud, Pub/Sub).
resource "google_compute_router" "r" {
  for_each = local.subnets
  name     = "wire-router-${each.key}"
  region   = each.value.region
  network  = google_compute_network.vpc.id
}

resource "google_compute_router_nat" "nat" {
  for_each                           = local.subnets
  name                               = "wire-nat-${each.key}"
  region                             = each.value.region
  router                             = google_compute_router.r[each.key].name
  nat_ip_allocate_option             = "AUTO_ONLY"
  source_subnetwork_ip_ranges_to_nat = "ALL_SUBNETWORKS_ALL_IP_RANGES"
}

# MongoDB 27017 only between the two clusters' pod and node ranges.
resource "google_compute_firewall" "mongo_internal" {
  name      = "wire-allow-mongo-internal"
  network   = google_compute_network.vpc.name
  direction = "INGRESS"
  source_ranges = [
    local.subnets.central.cidr, local.subnets.central.pods,
    local.subnets.east.cidr, local.subnets.east.pods,
  ]
  allow {
    protocol = "tcp"
    ports    = ["27017"]
  }
}

# Global external IP for the multi-cluster Gateway (no domain: plain HTTP on this IP for the POC).
resource "google_compute_global_address" "gateway" {
  name       = "wire-gateway-ip"
  depends_on = [google_project_service.apis]
}

# Fixed internal IPs for the five MongoDB members: 3 in central, 2 in east. Each pod gets its own
# internal load balancer (global access) so members reach each other across regions.
locals {
  mongo_members = {
    "mongo-central-0" = "central", "mongo-central-1" = "central", "mongo-central-2" = "central",
    "mongo-east-0"    = "east", "mongo-east-1" = "east",
  }
}

resource "google_compute_address" "mongo" {
  for_each     = local.mongo_members
  name         = each.key
  region       = local.subnets[each.value].region
  subnetwork   = google_compute_subnetwork.gke[each.value].id
  address_type = "INTERNAL"
}
