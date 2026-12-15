# Deploy to GCP (project `wireplatformservice`, us-central1 + us-east1)

```
PR -> CI (build, unit, integration, local e2e, Trivy fs, terraform validate)
main -> CI -> Build (Jib) -> Scan (Trivy) -> Sign (cosign) -> Stage (idle colour, both clusters, smoke test)
     -> Approve (GitHub environment "production") -> Blue/Green 10% -> 50% -> 100% with monitoring -> Rollback on failure
```

## What gets created
| Piece | Where |
|---|---|
| Project, APIs, VPC, subnets, Cloud NAT | `infra/terraform` |
| 2 GKE Autopilot clusters `wire-central` (config cluster) and `wire-east`, fleet, multi-cluster Services and Gateway | Terraform |
| Artifact Registry `us-docker.pkg.dev/wireplatformservice/wire` | Terraform |
| Pub/Sub `wire-ledger-events` -> BigQuery `wire_analytics.clearance_ledger` (+ `_dedup` view, DLQ) | Terraform |
| Secret Manager: shared HMAC secret, Mongo root/app passwords, replica-set keyfile (generated) | Terraform |
| Workload Identity Federation for GitHub; deployer and terraform service accounts | Terraform |
| Global IP `wire-gateway-ip`, uptime check + alert | Terraform |
| Backup bucket `wireplatformservice-wire-backups` (US multi-region), backup and restore-test service accounts | Terraform (`backup.tf`) |
| MongoDB backups: CronJob every 6 hours in wire-central; restore test twice a week | `deploy/scripts/backup-up.sh`, `docs/BACKUP-RESTORE.md` |
| MongoDB 7.0 replica set: 3 members us-central1, 2 members us-east1, one internal LB per member | `deploy/scripts/mongo-up.sh` |
| 4 services x {blue,green} x 2 clusters, HPA, PDB, NetworkPolicy | `deploy/scripts/deploy.sh` |
| OTel collector -> Google Managed Prometheus (+ Grafana Cloud when credentials exist) | `deploy/scripts/observability.sh` |
| Grafana Kubernetes monitoring, both clusters (only with Grafana Cloud credentials) | `deploy/scripts/observability.sh`, `deploy/k8s/grafana-k8s-monitoring.values.yaml` |

Public entry point: **https://app.wireplatformservice.com** (Cloud DNS zone `wireplatformservice-com`; Terraform adds the A record to the
Gateway IP and a Google-managed certificate through Certificate Manager with DNS authorization). Port 80 redirects to HTTPS. Only `/`,
`/app.js`, `/app.css`, `/api/*` and `/actuator/health/readiness` are routed; `/actuator/prometheus` is never exposed.

**Control plane:** both clusters have **no public IP endpoint**. They are reached only through the DNS-based endpoint, and every call must
authenticate with Google IAM (`gcloud container clusters get-credentials ... --dns-endpoint`). GitHub-hosted runners can therefore deploy without
an IP allowlist and without self-hosted runners.

**DNSSEC:** the zone has DNSSEC on; the DS record (key tag 42415, RSASHA256, SHA256) must exist at the domain registrar. Terraform does not touch it.

## One-time setup (you)
1. Tools: `gcloud` (logged in as an owner of the billing account), `terraform`, `gh`.
2. `cp infra/terraform/terraform.tfvars.example infra/terraform/terraform.tfvars` and fill in `organization_id`, `hierarchy_mode`, the folder inputs, `labels` and `billing_account` (see
   [GCP-HIERARCHY.md](GCP-HIERARCHY.md); the organization is mandatory and the project always sits under a folder). The script skips project creation if the project already exists. The Cloud DNS zone
   `wireplatformservice-com` is expected in the same project; if it lives elsewhere set `dns_project`.
3. `scripts/bootstrap-gcp.sh` creates the project (if asked), the state bucket `wireplatformservice-tfstate` and applies Terraform once.
   Cluster creation takes 10-15 minutes.
4. Repository **variables** (Settings -> Secrets and variables -> Actions -> Variables). Authentication uses WIF, so no keys are needed. Because this repository is public, store the billing account and alert email as **secrets**, not variables: `GCP_BILLING_ACCOUNT` and `ALERT_EMAIL` (required: alerts are sent there).

   | Variable | Value |
   |---|---|
   | `GCP_PROJECT_ID` | `wireplatformservice` |
   | `WIF_PROVIDER` | `terraform output -raw wif_provider` |
   | `DEPLOYER_SA` | `terraform output -raw deployer_sa` |
   | `TERRAFORM_SA` | `terraform output -raw terraform_sa` |
   | `TF_STATE_BUCKET` | `wireplatformservice-tfstate` |
   | `GCP_ORG_ID` / `GCP_FOLDER_ID` | only if you set them in tfvars |
   | `APP_HOSTNAME` (optional) | defaults to `app.wireplatformservice.com` |
5. Environments: create `production` (add yourself as required reviewer) and `infra`.
   Limit both environments to `main`. Required reviewers are free on public repositories; private ones need GitHub Team or Enterprise.
6. Actions -> **Infra** -> Run workflow (apply = true, platform = true): MongoDB replica set and collectors.
7. Grafana Cloud (optional): in your stack open *Connections -> OpenTelemetry -> Configure* and copy the OTLP endpoint, instance ID and create a token that may write metrics and logs. Then
   ```
   printf '%s' 'https://otlp-gateway-<zone>.grafana.net/otlp' | gcloud secrets versions add grafana-cloud-otlp-endpoint --data-file=- --project wireplatformservice
   printf '%s' '<instance id>' | gcloud secrets versions add grafana-cloud-instance-id --data-file=- --project wireplatformservice
   printf '%s' '<token>'       | gcloud secrets versions add grafana-cloud-token       --data-file=- --project wireplatformservice
   ```
   and re-run **Infra** (platform) so collectors pick them up. Import the dashboards as described in `deploy/grafana/README.md`.
   Alerts come from Terraform and need the `ALERT_EMAIL` secret: see [ALERTING-STRATEGY.md](ALERTING-STRATEGY.md).
8. Merge to `main`, run the **Infra** workflow (step 6), then set the variable `RELEASE_ENABLED=true` (the release is skipped until then, because it needs MongoDB) and run **Release**. The first release goes live on blue at 100%; later releases stage green, wait for approval, then shift traffic.
   On the very first release the Gateway needs about 10 minutes and the managed certificate up to ~45 minutes, so the smoke test waits that long.

## Release, cutover, rollback
* A release **stops before deploying** if the live route cannot be read, or if both or neither colour has traffic. For a split
  left by an interrupted release, run **Rollback** `switch` to one colour first.
* **Stage** deploys the idle colour to both clusters and runs the e2e suite through the Gateway, pinned to that colour with `x-wire-track`. It submits one wire with a new `SMOKE-` ID that must settle.
* **Approve** is the `production` environment gate.
* **Cutover** moves 10% -> 50% -> 100%, running `deploy/scripts/monitor.sh` after each step (reads and a new $1 `SMOKE-` wire each minute pinned to the new colour, which must settle, then its 5xx ratio, the public API's p90 latency and failed wires). Any failure restores 100% to the previous colour.
* **Rollback** workflow: `switch` sends 100% to a colour that is still deployed; `retire` removes an idle colour.

## HA / DR proof (run and keep the output)
| Test | Do | Expect |
|---|---|---|
| Pod loss | `kubectl -n wire delete pod -l app=user-wire-transaction,track=blue` while `E2E` loops | no failed requests (PDB, 2+ replicas, preStop drain) |
| Mongo member loss | delete `mongo-central-0` (the primary) | election in ~10 s, writes resume, `wire_health_up{component="mongo"}` dips then recovers |
| Publisher failover | delete the pod where `wire_publisher_is_leader == 1` | standby takes the lease within `lease-ttl` (30 s); BigQuery row count keeps growing, no gaps (checkpoint) |
| Region loss (east) | scale `wire-east` deployments to 0 or remove the cluster's backend | Gateway serves from us-central1 only; Mongo keeps majority (3 of 5) |
| Region loss (central) | scale `mongo-central` to 0 | **no primary** (2 of 5 members): this is the designed manual-DR case. Promote east: `rs.reconfig(cfg, {force:true})` with only the east members, RTO 15-30 min, then point services at it (MONGO_URI already lists all five) |
| Bad release | push a build whose `/actuator/health/readiness` fails | Stage smoke test fails, nothing reaches users; or monitor fails during cutover and traffic returns to the old colour |

## Known limits of this POC
* IAP and Cloud Armor are not configured; the app trusts `X-Goog-Authenticated-User-Email` only if IAP is added in front, otherwise users appear as `local-user`.
* Not verified against live GCP yet: the DNS-endpoint flags and Terraform fields, and the `networking.gke.io/certmap` annotation on the multi-cluster Gateway class. Review the first `terraform plan` and Gateway status.
* MongoDB traffic is not TLS-encrypted inside the VPC (keyfile auth + NetworkPolicy + firewall only).
* Terraform state contains the generated secrets: keep the state bucket private (it has versioning on).
* Terraform SA has `roles/owner` on the project; scope it down before using this beyond a POC.
* Binary Authorization policy is not enforced; images are signed with cosign (keyless) but the cluster does not verify them yet.
* Old colour keeps running after a cutover (fast rollback) until you run Rollback -> retire.
