# MongoDB backup and restore

Status: **written and tested with stand-ins in CI; not yet run against the live project.** Until the steps under
"First run" have been done and the restore test has passed once, treat this as not in place. This is a proof of
concept with synthetic data; nothing here makes it a system of record for real money.

## What is protected

All MongoDB data: wires (`user-wire-transaction`), verification records (`wire-verification`), the clearance ledger
(`wire-clearance`) and the `admin` database (users and roles). BigQuery analytics are derived from the ledger and are
not backed up separately.

## How it works

| Piece | Detail |
|---|---|
| Method | `mongodump --oplog --gzip --archive` read from a **secondary**, so the primary is not loaded and the archive is consistent to one moment |
| Schedule | CronJob `mongo-backup` in `wire-central`, every 6 hours (`17 */6 * * *` UTC; `BACKUP_SCHEDULE` changes it) |
| Where | Cloud Storage bucket `wireplatformservice-wire-backups`, US multi-region, so either GKE region can be lost |
| Layout | `mongo/rs0/<UTC stamp>/` holding `dump.archive`, `before.json`, `after.json`, `checksums.txt`, and `_SUCCESS` last |
| Retention | 35 days (`backup_retention_days`); deleted or overwritten objects stay recoverable 7 days (versioning) |
| Access | The backup pod may only add objects. It cannot read or delete them. The restore test may only read |
| Login | MongoDB user `wirebackup` with the read-only `backup` role (created by `mongo-up.sh`, password in Secret Manager `wire-mongo-backup`) |
| Code | `infra/terraform/backup.tf`, `deploy/k8s/mongo-backup.yaml.tmpl`, `deploy/scripts/backup-up.sh` |

**Recovery point objective: up to 6 hours of writes can be lost.** This is a scheduled dump, not point-in-time
recovery. Real point-in-time recovery needs a continuous oplog archive, which is not built (see Limits).

## Restore test

`deploy/scripts/restore-test.sh`, run by the **Backup restore test** workflow on Mondays and Thursdays and on demand:

1. Picks the newest backup that has `_SUCCESS`. **Fails if there is none, or if it is older than 13 hours.**
2. Starts a pod in `wire-east` with a throwaway MongoDB (loopback only, no disk, no link to the real replica set).
3. Downloads the archive, checks its SHA-256, runs `mongorestore --oplogReplay`.
4. Counts every application collection and compares with `before.json` and `after.json`. Documents keep arriving while
   a dump runs, so a faithful copy holds a count **between** the two. Fewer, more, a missing collection, or an
   empty backup all fail (`deploy/backup/verify.js`, tested by `verify.test.js`).
5. Prints `PASS` with the elapsed seconds. That time, for the current data size, is the measured restore time to quote;
   it covers pod start and download, not DNS or traffic switching.

A failed workflow run is the alarm. It is not wired to paging. Run it by hand with
`gh workflow run backup-restore-test.yml` (optionally `-f backup=mongo/rs0/<stamp>`).

## First run (live changes, in this order)

1. Merge this change. Run **Infra** with `apply` ticked: creates the bucket, its two permissions and the new
   `wire-mongo-backup` secret.
2. Run **Infra** with `platform` ticked (`apply` may stay off): `mongo-up.sh` creates the `wirebackup` user, then
   `backup-up.sh` installs the CronJob.
3. Do not wait for the schedule: `kubectl --context <central> -n wire create job --from=cronjob/mongo-backup first-backup`.
   Watch it with `kubectl -n wire logs job/first-backup -c upload`.
4. Run **Backup restore test**. It must print `PASS`.
5. Record the elapsed time and the data size here.

Cost, roughly: Cloud Storage a few cents a month at this data size; one small pod for a few minutes every 6 hours;
a restore test pod (0.5 vCPU, 1 GiB) for a few minutes twice a week. It adds no persistent disk, so the regional SSD
quota is untouched.

## Restoring for real (not rehearsed)

Use only after the restore test has passed. These steps are written from the design, not from a drill.

1. Stop writes: scale the four services to 0 in both clusters (`deploy/scripts/scale.sh`).
2. Decide the target: a new replica set, or the existing one wiped. Never restore over a set that still holds good data.
3. Download the archive: `gcloud storage cp gs://wireplatformservice-wire-backups/mongo/rs0/<stamp>/dump.archive .`
4. On the new primary: `mongorestore --gzip --archive=dump.archive --oplogReplay --drop` with root credentials.
5. Compare counts with `before.json` and `after.json` in the same folder.
6. Bring the services back one at a time and run the smoke test.
7. Writes after `<stamp>` are lost. Wires accepted after that time need to be found from users' own records and resubmitted
   with new IDs only after checking the ledger for the old ID (see `RUNBOOKS.md`, `WireFailedWires`).

## Limits (honest list)

- Not point-in-time: up to 6 hours of writes lost.
- Backups run only from `wire-central`. If that region is lost, no new backup is taken until the CronJob is installed in
  `wire-east`; existing backups are safe in the multi-region bucket.
- No alert fires when a backup is late; the only check is the restore-test workflow failing (twice a week).
- The restore test proves the archive restores and the counts match. It does not prove application correctness on the
  restored data, nor that a restore into a full replica set works.
- Backups hold customer and transaction data (synthetic today). The bucket blocks public access and uses Google-managed
  encryption keys, not customer-managed keys.
- `mongodump` and the cloud SDK image tags (`mongo:7.0`, `google-cloud-cli:slim`) are not pinned by digest.
