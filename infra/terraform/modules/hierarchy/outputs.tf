output "project_id" {
  description = "Project ID. Resources that use it wait for the project when Terraform manages it."
  value       = var.manage_project ? google_project.this[0].project_id : var.project_id
}

output "folder_id" {
  description = "Numeric folder ID that holds the project"
  value       = local.folder_id
}

output "folder_created" {
  value = local.create_folder
}

output "parent" {
  description = "Resource hierarchy path of the project's parent"
  value       = "folders/${local.folder_id}"
}
