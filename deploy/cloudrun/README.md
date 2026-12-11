# Deploying to Google Cloud Run (guide, not yet executed)

This folder prepares a deploy; **nothing here has been run against a real GCP project**. Following
it creates billable resources (Cloud SQL, Memorystore, a VPC connector). Delete them afterwards.
Design reasoning: ADR 0013.

## Target architecture

```
Cloud Scheduler ──POST /reconciliations──┐
                                         ▼
Internet ──HTTPS──► Cloud Run service ┌─ app container (this image)
                                      └─ cloud-sql-proxy sidecar ──► Cloud SQL (PostgreSQL 16)
                         │ VPC connector
                         ├──► Memorystore (Redis)
                         └──► Kafka (e.g. Confluent Cloud / Managed Kafka)
```

## Steps

Set variables once:

```bash
PROJECT_ID=your-project   REGION=asia-southeast2   INSTANCE_NAME=ledger-pg
gcloud config set project $PROJECT_ID
gcloud services enable run.googleapis.com sqladmin.googleapis.com artifactregistry.googleapis.com \
  secretmanager.googleapis.com redis.googleapis.com vpcaccess.googleapis.com cloudscheduler.googleapis.com
```

1. **Image** (Artifact Registry):
   ```bash
   gcloud artifacts repositories create ledger --repository-format=docker --location=$REGION
   gcloud builds submit --tag $REGION-docker.pkg.dev/$PROJECT_ID/ledger/payment-ledger-service:latest
   ```
2. **Database** (Cloud SQL, managed backups and failover; see the "database in Docker?" note below):
   ```bash
   gcloud sql instances create $INSTANCE_NAME --database-version=POSTGRES_16 --region=$REGION --tier=db-f1-micro
   gcloud sql databases create ledger --instance=$INSTANCE_NAME
   gcloud sql users create ledger --instance=$INSTANCE_NAME --password="$(openssl rand -base64 24)"
   ```
   Store that password in Secret Manager as `ledger-db-password`. Flyway creates the schema on first start.
   Also store the bootstrap admin API key (at least 32 characters, ADR 0020) as `ledger-admin-api-key`:
   ```bash
   openssl rand -base64 32 | tr -d '\n' | gcloud secrets create ledger-admin-api-key --data-file=-
   ```
   Without it the service starts, but no client exists, so every API call returns 401.
3. **Runtime identity**: service account `ledger-runtime` with roles `cloudsql.client` and
   `secretmanager.secretAccessor`.
4. **Redis**: `gcloud redis instances create ledger-redis --region=$REGION --size=1` plus a
   Serverless VPC connector `ledger-connector`. Put the Redis IP in `REDIS_HOST`.
5. **Kafka**: use a managed Kafka and set `KAFKA_BOOTSTRAP_SERVERS` (SASL settings would go in
   `spring.kafka.properties`). For a cheap demo without Kafka, set
   `LEDGER_OUTBOX_PUBLISHER_ENABLED=false`: events still accumulate safely in the outbox.
6. **Deploy**: replace the placeholders in `service.yaml`, then
   `gcloud run services replace deploy/cloudrun/service.yaml --region $REGION`.
7. **Reconciliation**: create a Cloud Scheduler job that sends `POST /reconciliations` nightly with
   a unique `Idempotency-Key` header (e.g. the date) and an `X-API-Key` header. The endpoint is
   ADMIN-only, so first create a separate ADMIN client for the scheduler with `POST /admin/clients`
   (`{"name":"scheduler","role":"ADMIN"}`). Its key can then be replaced without touching the
   bootstrap key.

## Why these choices

- **Cloud SQL, not a database container**: backups, point-in-time recovery, patching and failover
  are the hard part of running a database; a managed service does them.
- **Proxy sidecar**: encrypted, IAM-authorized connection to Cloud SQL with no code change; the app
  still talks to `localhost:5432`.
- **min instances 1 + CPU always on**: Cloud Run normally throttles CPU between requests and can
  scale to zero. The outbox poller and scheduled jobs run *between* requests, so they would stall.
- **Scheduler instead of in-app cron** with several instances: one trigger, one run.
- **Secrets from Secret Manager**, never in the YAML or the image.

## Clean up

```bash
gcloud run services delete payment-ledger-service --region $REGION
gcloud sql instances delete $INSTANCE_NAME
gcloud redis instances delete ledger-redis --region $REGION
```
