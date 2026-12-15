# Deployment guide

## Local smoke test

1. Install Docker Engine and Docker Compose.
2. Copy `.env.example` to `.env`.
3. Generate unique random values for `POSTGRES_PASSWORD`, `JWT_ACCESS_SECRET`, and `JWT_REFRESH_SECRET` (at least 32 random characters for each JWT secret).
4. For push delivery, add the Firebase service-account JSON to `FIREBASE_SERVICE_ACCOUNT_JSON` in the private `.env` file. Never commit it.
5. Run:
   ```sh
   docker compose up --build -d
   docker compose logs -f api dispatch-worker
   ```
6. Check `http://localhost:8080/health`; expected response is `{"status":"ok","database":"connected"}`.
7. Stop with `docker compose down`. Keep the database volume; use `docker compose down -v` only when intentionally deleting all local data.

The compose stack applies both SQL migrations to a new database and starts the API plus the dispatch worker. Its internal PostgreSQL connection is explicitly non-TLS; for a managed database, set `DATABASE_SSL=true` and configure certificate verification (`DATABASE_SSL_REJECT_UNAUTHORIZED=true`) as required by the provider. Existing persistent database volumes do not automatically rerun init scripts; apply any new migration manually to those databases.

## Notification and security-provider setup

- Register a device's FCM token with the authenticated API at `POST /v1/devices/tokens`.
- The worker sends FCM alerts only to active tokens belonging to workspace members with SOS alerts enabled.
- Configure a security provider only after verifying its identity, HTTPS endpoint, delivery contract and response procedure. Add the provider to `dispatch_provider_config`; `signing_secret_ref` must name an environment variable, not contain the secret. Supply the matching secret through the deployment secret manager (for example `CJASOS_PROVIDER_MAIN_SECRET`).
- Webhook requests use HMAC-SHA256 signatures and a timestamp. Provider receivers must validate the signature, enforce a short timestamp window and deduplicate event IDs.
- No automated police or ambulance API dispatch is implemented. The app's South African emergency dialer shortcuts remain user-initiated.

## Before internet exposure

- Put the API behind HTTPS/TLS and a managed reverse proxy or gateway.
- Set a strict `CORS_ORIGIN`; do not leave it open to arbitrary browser origins.
- Use a managed secret store; never commit `.env` or credentials.
- Add a production-grade edge/API rate limiter and monitor authentication abuse.
- Configure private object storage and pre-signed upload/download flows; the current API only registers metadata for objects already uploaded.
- Configure APNs for iOS, SMS fallback, and verified private security-provider delivery.
- Add monitoring, backups, restore drills, audit review and data-retention/deletion jobs.
- Complete penetration testing, privacy/legal review and physical-device testing.
- Supply the deployed HTTPS API base URL in the Android sign-in screen. Android email/password registration and login now store session tokens encrypted with Android Keystore and register the FCM device token after sign-in.
- Complete the incident history/review UI, live-location sharing and full location-permission explanations, camera/video capture and evidence-upload flows; finish the iOS native app shell.
- Test sign-in and real push delivery on a physical Android phone. A successful APK build or backend integration test does not prove a phone received an FCM alert.

**Not production-ready:** Do not rely on this deployment for real emergency response until all release gates in `ARCHITECTURE.md` have passed.
