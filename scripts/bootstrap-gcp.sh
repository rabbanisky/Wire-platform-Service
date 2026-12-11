#!/usr/bin/env bash
# One-time, run by a human (your own gcloud login): creates the Terraform state bucket and applies infra locally the
# first time. After that the infra workflow takes over through Workload Identity Federation.
#   scripts/bootstrap-gcp.sh   (needs infra/terraform/terraform.tfvars; see terraform.tfvars.example)
set -euo pipefail
cd "$(dirname "$0")/../infra/terraform"
PROJECT="$(grep -E '^project_id' terraform.tfvars | sed 's/.*"\(.*\)"/\1/')"
BUCKET="${PROJECT}-tfstate"
CREATE="$(grep -E '^create_project' terraform.tfvars | grep -c true || true)"

# The state bucket needs a project; with create_project=true we create the project first with a local state.
if [ "$CREATE" = "1" ] && ! gcloud projects describe "$PROJECT" >/dev/null 2>&1; then
  BA="$(grep -E '^billing_account' terraform.tfvars | sed 's/.*"\(.*\)"/\1/')"
  ORG="$(grep -E '^org_id' terraform.tfvars | sed 's/.*"\(.*\)"/\1/')"
  FOLDER="$(grep -E '^folder_id' terraform.tfvars | sed 's/.*"\(.*\)"/\1/')"
  PARENT=()   # personal accounts have no organization: create the project without a parent
  if [ -n "$FOLDER" ]; then PARENT=(--folder="$FOLDER"); elif [ -n "$ORG" ]; then PARENT=(--organization="$ORG"); fi
  gcloud projects create "$PROJECT" "${PARENT[@]}"
  gcloud billing projects link "$PROJECT" --billing-account="$BA"
fi
gcloud services enable storage.googleapis.com --project "$PROJECT"
gsutil ls -b "gs://$BUCKET" >/dev/null 2>&1 || {
  gsutil mb -p "$PROJECT" -l us-central1 -b on "gs://$BUCKET"
  gsutil versioning set on "gs://$BUCKET"
}
# Project already exists now, so Terraform must not try to create it again.
terraform init -reconfigure -backend-config="bucket=$BUCKET"
terraform import -var-file=terraform.tfvars 'google_project.this[0]' "$PROJECT" 2>/dev/null || true
terraform apply -var-file=terraform.tfvars
echo "state bucket: $BUCKET"; terraform output
