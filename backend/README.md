# CJASOS API

Node.js 20+ / TypeScript / Express / PostgreSQL + PostGIS.

## Run locally
1. Copy `.env.example` to `.env` and set strong JWT secrets.
2. Start PostgreSQL/PostGIS and apply `database/001_initial_safety_schema.sql`.
3. Install dependencies with `npm ci`.
4. Run `npm run build`, then `npm start`.
5. Run the outbox worker separately with `npm run worker`.

## Push notifications
Set `FIREBASE_SERVICE_ACCOUNT_JSON` in the worker's secret manager to the complete Firebase service-account JSON. Register Android FCM device tokens through `POST /v1/devices/tokens`. The worker only alerts members whose workspace consent has SOS alerts enabled. Invalid FCM registration tokens are deactivated.

## Security provider webhook
Add a workspace row to `dispatch_provider_config` only after independently verifying the provider and URL. Set `enabled=TRUE` only after a live test approved by the workspace owner. The `signing_secret_ref` column stores an environment-variable name, not a secret. The worker signs the exact request body using HMAC-SHA256 over `timestamp.body` and sends `X-CJASOS-Event-Id`, `X-CJASOS-Timestamp`, and `X-CJASOS-Signature`. Providers should reject stale timestamps and replayed event IDs.

## Safety
This worker does not contact police or ambulance services. It sends notifications to opted-in workspace devices and, only when explicitly configured, to a verified private security provider webhook. Until credentials, endpoints and end-to-end delivery are tested, do not rely on it for emergencies.
