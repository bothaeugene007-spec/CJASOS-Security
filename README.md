# CJASOS Security

A standalone family, household and farm safety platform. This repository is independent of Slip Vault.

## Implemented foundation

- PostgreSQL/PostGIS backend with family/business/farm workspaces and member roles.
- Email/password registration and login, scrypt password hashes, JWT access tokens and rotating refresh tokens.
- One-time, seven-day workspace invitations; invite acceptance is restricted to the invited email address.
- Per-member consent settings for live-location sharing and SOS alerts.
- Manual SOS incident creation and a durable dispatch outbox.
- Android app with account registration/sign-in, encrypted session tokens using Android Keystore, family workspace creation, invitation creation/acceptance, consent controls, and authenticated API calls.
- Android Guard Mode is explicitly armed by the user, runs a foreground microphone service with a persistent notification, and keeps a 12-second PCM ring buffer in memory.
- Manual SOS saves the pre-trigger buffer as a local WAV snapshot and submits an authenticated SOS incident when the user is signed in and has a workspace.
- Android consent-based live incident location: the user grants location permission and enables sharing; GPS updates are sent only for an active SOS through a visible location foreground service. Updates are rejected by the API without current consent or when the incident is not owned by the sending user.
- Android FCM token registration, message receiver and backend dispatch-worker integration.
- South African user-initiated emergency dialer shortcuts: 10111 (police), 10177 (ambulance), 112 (mobile emergency).
- PostgreSQL integration tests and Android ring-buffer unit tests run in GitHub Actions.

## Not yet implemented or verified

- Automated distress-acoustic detection and enrolled-speaker recognition models.
- Automatic geofence detection. Live incident location sharing is implemented but still requires physical-device testing.
- Post-trigger audio/video capture and camera evidence workflow.
- Secure object-storage upload/download, resumable transfer and evidence review UI. The API currently accepts evidence metadata for objects uploaded elsewhere.
- SMS fallback and APNs delivery.
- Production backend hosting, Firebase Admin service credentials, real phone-to-phone push verification and security-provider webhook configuration.
- Full iOS app shell, Keychain/auth integration and signed iOS distribution build.
- Production hardening, independent penetration testing, privacy/legal review, backup/restore drills and retention/deletion automation.

## Safety and privacy rules

1. Guard Mode is off by default and only listens after an explicit user action.
2. A persistent armed indicator remains visible while the Android microphone foreground service is active.
3. Microphone permission is requested before arming. Location permission is requested only after the user enables live-location consent; sharing starts only for an active SOS and remains visible through a foreground-service notification. Camera permission is declared, but camera capture is not implemented.
4. Unknown voice alone must never trigger external dispatch. The backend safety gate requires corroborating signals or a qualifying distress confirmation.
5. No police or ambulance API dispatch is implemented. Emergency calls are user-initiated through the phone dialer.
6. Do not rely on this prototype for emergency protection. Live emergency use requires end-to-end device testing, verified alert delivery, provider validation and independent security review.

## Repository layout

- `backend/`: TypeScript API and dispatch worker.
- `database/`: PostgreSQL/PostGIS migrations.
- `android/`: Android/Kotlin client.
- `ios/`: Swift ring-buffer core and tests; native app is not complete.
- `docs/`: architecture, API and operational runbooks.

## Development

See `backend/README.md`, `database/README.md`, `docs/API.md` and `docs/DEPLOYMENT.md`. Docker Compose starts PostgreSQL/PostGIS, the API and dispatch worker for local testing.

## Build status (16 Dec 2026)

- Backend TypeScript compilation, PostgreSQL/PostGIS API integration tests, and full Docker Compose API/worker/database startup health check: passing in GitHub Actions.
- Android debug build and AudioRingBuffer unit tests: passing in GitHub Actions. The APK contains the implemented Android foundation listed above; it is not a production-signed release.
- Firebase Android client configuration matches project `cjasos-security` and package `za.co.cjasos.security`. Live FCM delivery is not verified until a production API is hosted, Firebase Admin credentials are configured privately, and alerts are tested on physical devices.
- Database TLS is configurable with `DATABASE_SSL`; Docker Compose explicitly uses non-TLS for its private internal database network. Enable TLS and certificate verification for managed database endpoints as required by the provider.
- No production deployment, live emergency response, evidence upload service or iOS app build is claimed complete.
