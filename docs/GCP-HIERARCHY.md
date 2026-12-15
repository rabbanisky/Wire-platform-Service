# GCP resource hierarchy, IAM and guardrails

Status: **implemented in Terraform and tested offline (provider mocked). Not applied to a real organization.** The live
project `wireplatformservice` currently has **no parent** (it sits outside any organization or folder). Nothing in this
document is true of the live project until the migration below has been done by a person with organization rights.

## Hierarchy

```mermaid
flowchart TD
  O["Organization (exists; provided by the administrator)"]
  F["Folder<br/>MODEL A: existing, supplied by folder_id<br/>MODEL B: created by Terraform under the organization"]
  P["Project (project_id)<br/>GKE wire-central + wire-east, Mongo, Pub/Sub, BigQuery"]
  O --> F --> P
  G["Guardrails (org policies)<br/>on the folder (MODEL B) or the project (MODEL A)"] -.-> F
  G -.-> P
```

Terraform **never creates an organization** and **never creates a project directly under one**: the project's parent is
always a folder. A separate secondary project is not built: the platform runs two regions in one project.

## Choose a model (`hierarchy_mode`, no default)

| | MODEL A `existing_folder` | MODEL B `create_folder` |
|---|---|---|
| `organization_id` | required | required |
| `folder_id` | required, numeric | must be empty (fails otherwise) |
| `folder_display_name` | ignored | required, 3-30 characters |
| Folder | not touched | created under the organization, `deletion_protection` |
| Guardrails `auto` scope | project (the folder may be shared) | folder (dedicated) |

## Variables

| Variable | Required | Notes |
|---|---|---|
| `organization_id` | yes | numeric, `gcloud organizations list` |
| `hierarchy_mode` | yes | `existing_folder` or `create_folder` |
| `folder_id` / `folder_display_name` | by mode | see above |
| `project_id` | yes (default `wireplatformservice`) | 6-30 characters, lowercase, digits, hyphens |
| `project_name` | no | human-readable |
| `billing_account` | when Terraform manages the project | `XXXXXX-XXXXXX-XXXXXX`; store as a secret (public repo) |
| `create_project` | no | true: create a NEW project under the folder |
| `manage_existing_project` | no | true: manage an existing project (import and move it first) |
| `labels` | `environment`, `owner`, `cost_center` required | `application` and `managed_by` default; lowercase, digits, `_`, `-` only |
| `team_principals`, `iam_scope`, `terraform_owner_during_migration` | no | IAM, below |
| `guardrail_policies`, `guardrails_scope` | no | all off by default |

Invalid input fails at plan time with a message naming the variable. Example values (placeholders only) are in
`infra/terraform/terraform.tfvars.example`. In GitHub Actions the Infra workflow reads repository **variables**
`GCP_ORG_ID`, `GCP_HIERARCHY_MODE`, `GCP_FOLDER_ID`, `GCP_FOLDER_NAME`, `LABEL_ENVIRONMENT`, `LABEL_OWNER`,
`LABEL_COST_CENTER` (and optionally `GCP_MANAGE_EXISTING_PROJECT`, `TEAM_PRINCIPALS_JSON`, `IAM_SCOPE`,
`TERRAFORM_OWNER_DURING_MIGRATION`, `GUARDRAIL_POLICIES_JSON`, `GUARDRAILS_SCOPE`). **Until the required ones are set,
every Infra run fails at plan.** That is intended: it will not silently fall back to an unparented project.

## Deploy

MODEL A, existing folder:
```
cd infra/terraform
cp terraform.tfvars.example terraform.tfvars        # organization_id, hierarchy_mode = "existing_folder", folder_id, labels
terraform init -backend-config="bucket=<state bucket>"
terraform plan  -var-file=terraform.tfvars
terraform apply -var-file=terraform.tfvars
```
MODEL B, Terraform-managed folder: set `hierarchy_mode = "create_folder"`, `folder_id = ""`, `folder_display_name`.
New project: set `create_project = true` (and `billing_account`). `scripts/bootstrap-gcp.sh` does the first run for a
brand-new project, creating the folder first in MODEL B and importing it.

## Moving the existing project (live change, needs an organization administrator)

Today: no parent. Terraform cannot move it with its own service account (it has no organization permission, and should
not). A person does:

1. Choose the model and set the repository variables above (`GCP_MANAGE_EXISTING_PROJECT` stays unset).
2. MODEL B only: create the folder by running Infra once, or `gcloud resource-manager folders create`.
3. `gcloud beta projects move wireplatformservice --folder=<FOLDER_ID>` (needs `roles/resourcemanager.projectMover` on the
   destination and `resourcemanager.projects.move` on the project). **Effects:** the project starts inheriting the folder's and
   organization's IAM and any organization policies. Check them first (`gcloud resource-manager org-policies list --folder=<ID>`).
4. Import and start managing it: set the repository variable `GCP_MANAGE_EXISTING_PROJECT` to `true` and make sure the secret
   `GCP_BILLING_ACCOUNT` holds the project's real billing account. Run **Infra** with `apply` **unticked** first. The `import`
   block in `project.tf` imports the project during plan, and the plan lists what would change. Expect an in-place update of
   name, labels and `deletion_policy` (`auto_create_network` is ignored after creation, so the existing `default` network is never deleted as a side effect);
   **stop if the plan wants to replace or destroy the project**: the workflow also refuses any plan that deletes or replaces a
   `google_project` or `google_folder` (step "Refuse a plan that deletes or replaces ..."). Then run it again with `apply` ticked.
   Afterwards the import block does nothing and may be removed.

## IAM model (`modules/project-iam`)

IAM **member** resources only (additive). They cannot remove access given by the organization, a folder, or another tool,
so they cannot fight inherited policy. Roles are predefined. Principals are variables; none is invented.

| Identity | Granted at | Roles |
|---|---|---|
| Dev team (`team_principals.dev`) | project (or folder with `iam_scope = "folder"`) | container.clusterViewer, logging.viewer, monitoring.viewer, artifactregistry.reader, bigquery.dataViewer |
| Operations (`.ops`) | same | container.developer, logging.viewer, monitoring.editor, artifactregistry.reader, compute.viewer |
| SRE (`.sre`) | same | container.developer, logging.viewer, monitoring.admin, compute.viewer, gkehub.viewer, secretmanager.viewer |
| CI/CD service account (`wire-deployer`) | project | container.developer, container.clusterViewer, artifactregistry.writer, secretmanager.secretAccessor, compute.viewer, gkehub.viewer, monitoring.viewer, bigquery.dataViewer (deploy only; no provisioning roles) |
| Terraform service account (`wire-terraform`) | project | serviceusage.serviceUsageAdmin, resourcemanager.projectIamAdmin, iam.serviceAccountAdmin, iam.workloadIdentityPoolAdmin, container.admin, gkehub.admin, compute.admin, compute.networkAdmin, dns.admin, certificatemanager.owner, secretmanager.admin, artifactregistry.admin, pubsub.admin, bigquery.admin, storage.admin, monitoring.admin, logging.admin, iam.serviceAccountUser, binaryauthorization.policyEditor |

Inheritance: grants on a folder apply to every project below it, and organization-level grants apply to everything. Use
`iam_scope = "folder"` only for a folder dedicated to this platform. Validation rejects `roles/owner` and `roles/editor` in
every role list.

**Known limitation: roles/owner is still granted to the Terraform service account** while `terraform_owner_during_migration
= true` (the default). The least-privilege list above is a design that has **not yet been proven by a real apply**: removing
Owner before then could lock the pipeline out. Procedure: apply with the flag true (adds the roles, owner stays), run Infra
once more to prove the roles suffice, then set `TERRAFORM_OWNER_DURING_MIGRATION=false` and apply. The `owner_still_granted`
output and `iam_role_matrix` show the state. Even without Owner, `projectIamAdmin` lets the identity grant itself more, so it
stays safe only through its trust condition (main branch of one repository, `iam.tf`) and the protected `infra` environment.

## Organization policies (`modules/guardrails`)

**Nothing is enforced by default**, and nothing is ever set on the organization: only on the folder (MODEL B) or project
(MODEL A), or on the folder in MODEL A if you ask for `guardrails_scope = "folder"`. Needs `roles/orgpolicy.policyAdmin` on that
parent and the Organization Policy API (`orgpolicy.googleapis.com`, enabled by Terraform).

| Key in `guardrail_policies` | Constraint | Impact here |
|---|---|---|
| `vm_external_ip_deny_all` | compute.vmExternalIpAccess | No VM may have an external IP. GKE nodes here are private and egress uses Cloud NAT, so this should be safe; verify with `gcloud compute instances list`. |
| `disable_sa_key_creation` | iam.disableServiceAccountKeyCreation | No service account keys. CI uses Workload Identity Federation, so it should be unaffected. |
| `disable_sa_key_upload` | iam.disableServiceAccountKeyUpload | Same. |
| `uniform_bucket_level_access` | storage.uniformBucketLevelAccess | Buckets must use IAM only. State and backup buckets already do. |
| `public_access_prevention` | storage.publicAccessPrevention | Buckets cannot be public. None is. |
| `allowed_resource_locations` | gcp.resourceLocations | **High risk**: global resources (load balancer address, DNS, Secret Manager, certificates) can fail under a location allow list. Test in a scratch project first. |
| `allowed_services` | gcp.restrictServiceUsage | **High risk**: must list every API the platform and its dependencies use (see `local.apis` in `project.tf`), or API enablement fails. |

None of these has been applied to a real project; the "should be safe" statements come from reading the configuration, not
from a run.

## Security and protection

- State is remote (GCS, versioned). `*.tfvars` is git-ignored; only `terraform.tfvars.example` with placeholders is committed. No
  variable in this change holds a secret; no output prints one.
- The project has `deletion_policy = "PREVENT"` and a created folder has `deletion_protection = true`; the provider refuses to delete either (a `lifecycle.prevent_destroy` was not used because it also blocks the offline tests' cleanup). To really delete
  either, remove those settings in a reviewed change first, then destroy.
- Terraform runs through a dedicated service account that only the main branch of this repository can impersonate.
- The project cannot be created at organization level: `google_project.folder_id` is always set and `org_id` never is.
- Resource names and labels: `labels` needs `environment`, `application`, `owner`, `cost_center`, `managed_by`.

## Permissions needed by the person doing the first apply or move

Organization: `roles/resourcemanager.projectCreator` (new project) or `projectMover` (move); folder:
`roles/resourcemanager.folderAdmin` (MODEL B create) or `folderViewer` (MODEL A); billing account: `roles/billing.user`;
guardrails: `roles/orgpolicy.policyAdmin`. Required APIs: cloudresourcemanager, serviceusage, iam, orgpolicy (the rest are in
`local.apis`).

## Troubleshooting

| Message | Cause |
|---|---|
| `organization_id is required and must be the numeric organization ID` | `GCP_ORG_ID` unset, or a name was used |
| `existing_folder mode needs folder_id ...` / `create_folder mode must leave folder_id empty` | Mode and folder inputs disagree |
| `create_folder mode needs folder_display_name` | name missing or not 3-30 characters |
| `Every label value ...` | an email address or capital letters in a label |
| `Terraform manages the project, so billing_account is required` | `create_project` or `manage_existing_project` without billing |
| `Error 403 ... resourcemanager.projects.move` | the person moving lacks `projectMover` on the destination |
| `deletion_protection` / `deletion_policy` error on destroy | working as designed (see protection above) |

## Tests

`terraform test` in `infra/terraform/modules/{hierarchy,project-iam,guardrails}` with the Google provider mocked (no credentials,
nothing created). CI runs them on every pull request (`terraform-check`). They cover: existing-folder and created-folder
parenting (project's `folder_id` equals the supplied or created folder, `org_id` null), missing/invalid organization, folder
and mode, create-mode with a folder ID, separate IAM principals and role sets, no Owner/Editor, `deletion_policy = "PREVENT"`,
and guardrails off by default. A mocked apply proves the configuration's wiring, **not** that GCP accepts it.

## Limits

- Not applied to a real organization or project; the live project is still unparented.
- Terraform Owner removal is staged, not done (above).
- Only a single dedicated folder is modelled (no enterprise-folder nesting); no secondary project.
- Guardrails are folder or project level only; organization-level policy is out of scope by design.
- Organization-level and folder-level IAM written by others is not read or reconciled.
