# Security

This is a proof of concept with synthetic data. No money moves. This page says what the sign-in protects, how to turn it on,
and what it does not cover.

## Sign-in and roles

The public API (`/api/*` on the Gateway) needs a Google ID token. The page signs the person in with Google and sends the
token as `Authorization: Bearer ...`. App 1 checks, on every request:

| Check | Refused with |
|---|---|
| Signature, against Google's published keys | 401 |
| Issuer is Google, token not expired (30 s allowance) | 401 |
| Audience is this application's client ID | 401 |
| Google has verified the email address | 401 |
| The address is on a list below | 403 |

Roles come from three lists in configuration, never from the token. An address on no list has no access.

| Role | May do |
|---|---|
| `user` | Send wires. See and open only their own. See customer names only. |
| `analyst` | Everything a user can, and see every wire and the full customer details (addresses, limits, masked SIN). |
| `admin` | Everything an analyst can. Reserved for the approval and requeue actions still to come. |

An admin is also an analyst and a user; an analyst is also a user.

Ownership rules, covered by `AuthIT`:

* The submitter of a wire is the verified email address. The `X-Goog-Authenticated-User-Email` header is ignored.
* Someone else's wire looks the same as one that does not exist (404), in the list and when opened by ID.
* Sending another user's transaction ID is refused with 409, even if the content is identical, so their wire is never returned.

Public without sign-in: the page and its scripts, `/api/v1/auth/config` (the client ID is not a secret) and
`/actuator/**`. The Gateway routes only `/`, `/app.js`, `/app.css`, `/api/*` and the readiness probe; the collector scrapes
`/actuator/prometheus` inside the cluster.

## Turning it on

Until a client ID is configured, `deploy.sh` deploys with sign-in **off**, prints a warning, and the API is open as before.
With sign-in on, the service refuses to start without a client ID.

1. In the Google Cloud console open APIs & Services, Credentials, Create credentials, OAuth client ID, type **Web application**.
   Add `https://app.wireplatformservice.com` as an authorised JavaScript origin. No redirect URI is needed.
2. Repository **variable** `AUTH_GOOGLE_CLIENT_ID` = the client ID.
3. Repository **secrets** `AUTH_USERS`, `AUTH_ANALYSTS`, `AUTH_ADMINS`: comma-separated email addresses (secrets, because the
   repository is public). Any may be empty.
4. Run **Infra** with *apply* ticked, so the deployer may mint ID tokens for the release checks (`deployer_id_token` in `iam.tf`).
5. Run **Release**. The new build starts with sign-in on.

Changing a list needs a release, because the lists are deployed as environment variables.

## The release checks sign in too

The staged smoke test, the cutover monitor and the rollback monitor call the public API. With sign-in on they send a Google ID
token for the deployer service account (`.github/actions/wire-id-token`, audience = the client ID). `deploy.sh` adds that
account to the analysts, because the smoke test replays wires that were sent before sign-in existed, and only an analyst can
open those. The account is therefore a trusted CI identity: anyone who can run workflows in this repository can act as an analyst.

## Local runs

`scripts/run-local.sh` starts App 1 with `AUTH_ENABLED=false`, so everyone is `local-user` with analyst rights. Never set it in a
deployment. The metric `wire_auth_enabled` is 0 when sign-in is off, and the service logs `authentication_disabled`.

## Not covered yet

* Service-to-service calls still use the shared HMAC secret and one database login (findings H4, L1).
* Any signed-in user may send a wire for any customer ID; customers are not linked to users.
* The ID token lasts about an hour and is not refreshed: the page asks the person to sign in again.
* No approve or reject path for held wires, no audit trail of who changed what, no requeue tool.
* Cloud Armor and the TLS policy exist in the project but not in Terraform.
* MongoDB traffic is not encrypted inside the VPC, and the clusters do not check image signatures.
* No test has been run against a real Google token; the tests use tokens signed by a key made for the test and Google's real
  issuer and audience rules.
