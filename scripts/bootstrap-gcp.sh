#!/usr/bin/env bash
# One-time, run by a human (your own gcloud login): creates the Terraform state bucket and applies infra locally the
# first time. After that the infra workflow takes over through Workload Identity Federation.
#   scripts/bootstrap-gcp.sh   (needs infra/terraform/terraform.tfvars; see terraform.tfvars.example)
set -euo pipefail
cd "$(dirname "$0")/../infra/terraform"
PROJECT="$(grep -E '^project_id' terraform.tfvars | sed 's/.*"\(.*\)"/\1/')"
BUCKET="${PROJECT}-tfstate"
tfvar() { grep -E "^$1[[:space:]]*=" terraform.tfvars | head -1 | sed 's/^[^=]*=[[:space:]]*"\{0,1\}\([^"#]*\)"\{0,1\}.*/\1/' | sed 's/[[:space:]]*$//'; }
CREATE="$(grep -E '^create_project' terraform.tfvars | grep -c true || true)"
MANAGE="$(grep -E '^manage_existing_project' terraform.tfvars | grep -c true || true)"
ORG="$(tfvar organization_id)"; MODE="$(tfvar hierarchy_mode)"; FOLDER="$(tfvar folder_id)"; FOLDER_NAME="$(tfvar folder_display_name)"
[ -n "$ORG" ] || { echo "organization_id is required in terraform.tfvars (gcloud organizations list)"; exit 1; }
case "$MODE" in
  existing_folder) [ -n "$FOLDER" ] || { echo "hierarchy_mode existing_folder needs folder_id"; exit 1; } ;;
  create_folder) [ -z "$FOLDER" ] && [ -n "$FOLDER_NAME" ] || { echo "hierarchy_mode create_folder needs folder_display_name and an empty folder_id"; exit 1; } ;;
  *) echo "hierarchy_mode must be existing_folder or create_folder"; exit 1 ;;
esac

# A project is never created outside a folder. In create_folder mode the folder is created first (and imported below).
CREATED_FOLDER=""
if [ "$CREATE" = "1" ] && ! gcloud projects describe "$PROJECT" >/dev/null 2>&1; then
  if [ "$MODE" = create_folder ]; then
    CREATED_FOLDER="$(gcloud resource-manager folders create --display-name="$FOLDER_NAME" --organization="$ORG" --format='value(name)')"
    FOLDER="${CREATED_FOLDER#folders/}"
  fi
  BA="$(tfvar billing_account)"
  gcloud projects create "$PROJECT" --folder="$FOLDER"
  gcloud billing projects link "$PROJECT" --billing-account="$BA"
fi
gcloud services enable storage.googleapis.com --project "$PROJECT"
gsutil ls -b "gs://$BUCKET" >/dev/null 2>&1 || {
  gsutil mb -p "$PROJECT" -l us-central1 -b on "gs://$BUCKET"
  gsutil versioning set on "gs://$BUCKET"
}
terraform init -reconfigure -backend-config="bucket=$BUCKET"
# Whatever already exists must be imported so Terraform does not try to create it a second time.
[ -z "$CREATED_FOLDER" ] || terraform import -var-file=terraform.tfvars 'module.hierarchy.google_folder.this[0]' "$CREATED_FOLDER"
if [ "$CREATE" = "1" ] || [ "$MANAGE" = "1" ]; then
  terraform import -var-file=terraform.tfvars 'module.hierarchy.google_project.this[0]' "$PROJECT" 2>/dev/null || true
fi
terraform apply -var-file=terraform.tfvars
echo "state bucket: $BUCKET"; terraform output
