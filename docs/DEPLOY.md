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
| MongoDB 7.0 replica set: 3 members us-central1, 2 members us-east1, one internal LB per member | `deploy/scripts/mongo-up.sh` |
| 4 services x {blue,green} x 2 clusters, HPA, PDB, NetworkPolicy | `deploy/scripts/deploy.sh` |
| OTel collector -> Google Managed Prometheus (+ Grafana Cloud when credentials exist) | `deploy/scripts/observability.sh` |

No domain: the public entry point is `http://<wire-gateway-ip>` (plain HTTP, POC only). Only `/`, `/app.js`, `/app.css`, `/api/*` and
`/actuator/health/readiness` are routed by the Gateway; `/actuator/prometheus` is never exposed.

## One-time setup (you)
1. Tools: `gcloud` (logged in as an owner of the billing account), `terraform`, `gh`.
2. `cp infra/terraform/terraform.tfvars.example infra/terraform/terraform.tfvars` and fill in `billing_account` and `org_id` (or `folder_id`).
   If the project already exists set `create_project = false`.
3. `scripts/bootstrap-gcp.sh` creates the project (if asked), the state bucket `wireplatformservice-tfstate` and applies Terraform once.
   Cluster creation takes 10-15 minutes.
4. Repository **variables** (Settings -> Secrets and variables -> Actions -> Variables). No secrets are needed: everything uses WIF.

   | Variable | Value |
   |---|---|
   | `GCP_PROJECT_ID` | `wireplatformservice` |
   | `WIF_PROVIDER` | `terraform output -raw wif_provider` |
   | `DEPLOYER_SA` | `terraform output -raw deployer_sa` |
   | `TERRAFORM_SA` | `terraform output -raw terraform_sa` |
   | `TF_STATE_BUCKET` | `wireplatformservice-tfstate` |
   | `GCP_BILLING_ACCOUNT`, `GCP_ORG_ID` / `GCP_FOLDER_ID` | same as tfvars |
5. Environments: create `production` (add yourself as required reviewer) and `infra`.
   *Required reviewers on private repos need GitHub Team/Enterprise; on the free plan the approval gate cannot be enforced.*
6. Actions -> **Infra** -> Run workflow (apply = true, platform = true): MongoDB replica set and collectors.
7. Grafana Cloud (optional): in your stack open *Connections -> OpenTelemetry -> Configure* and copy the OTLP endpoint, instance ID and create a token. Then
   ```
   printf '%s' 'https://otlp-gateway-<zone>.grafana.net/otlp' | gcloud secrets versions add grafana-cloud-otlp-endpoint --data-file=- --project wireplatformservice
   printf '%s' '<instance id>' | gcloud secrets versions add grafana-cloud-instance-id --data-file=- --project wireplatformservice
   printf '%s' '<token>'       | gcloud secrets versions add grafana-cloud-token       --data-file=- --project wireplatformservice
   ```
   and re-run **Infra** (platform) so collectors pick them up. Import `deploy/grafana/wire-platform-dashboard.json` and `deploy/grafana/alert-rules.yaml`.
8. Merge to `main` (or run **Release**). The first release goes live on blue at 100%; later releases stage green, wait for approval, then shift traffic.

## Release, cutover, rollback
* **Stage** deploys the idle colour to both clusters and runs the e2e suite through the Gateway, pinned to that colour with `x-wire-track`.
* **Approve** is the `production` environment gate.
* **Cutover** moves 10% -> 50% -> 100%, running `deploy/scripts/monitor.sh` (readiness polling) after each step. Any failure restores 100% to the previous colour.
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
* HTTP only, no certificate (no domain). IAP and Cloud Armor are not configured; the app trusts `X-Goog-Authenticated-User-Email` only if IAP is added in front, otherwise users appear as `local-user`.
* MongoDB traffic is not TLS-encrypted inside the VPC (keyfile auth + NetworkPolicy + firewall only).
* Terraform state contains the generated secrets: keep the state bucket private (it has versioning on).
* Terraform SA has `roles/owner` on the project; scope it down before using this beyond a POC.
* Binary Authorization policy is not enforced; images are signed with cosign (keyless) but the cluster does not verify them yet.
* Old colour keeps running after a cutover (fast rollback) until you run Rollback -> retire.
