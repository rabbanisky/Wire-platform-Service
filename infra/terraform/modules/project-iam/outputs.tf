output "role_matrix" {
  description = "Who holds which roles, for review"
  value = {
    cicd      = { member = var.cicd_member, roles = sort(var.cicd_roles) }
    terraform = { member = var.terraform_member, roles = sort(concat(var.terraform_roles, var.terraform_owner_during_migration ? ["roles/owner (temporary)"] : [])) }
    teams     = { for t, p in var.team_principals : t => { principals = p, roles = lookup(var.team_roles, t, []) } }
    scope     = var.scope
  }
}

output "owner_granted" {
  description = "true while the temporary roles/owner on the provisioning identity exists"
  value       = var.terraform_owner_during_migration
}
