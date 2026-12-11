output "gateway_ip" { value = google_compute_global_address.gateway.address }
output "artifact_registry" { value = "us-docker.pkg.dev/${var.project_id}/wire" }
output "wif_provider" { value = google_iam_workload_identity_pool_provider.github.name }
output "deployer_sa" { value = google_service_account.deployer.email }
output "terraform_sa" { value = google_service_account.terraform.email }
output "clusters" { value = { for k, c in google_container_cluster.c : k => c.name } }
output "mongo_ips" { value = { for k, a in google_compute_address.mongo : k => a.address } }
output "hostname" { value = var.hostname }
