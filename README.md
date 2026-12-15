# CJASOS Security

A standalone family, household and farm safety platform. This repository is independent of Slip Vault.

## Product scope

- Family and business workspaces with invitations and per-member consent.
- Manual SOS, incident countdown and escalation state machine.
- Explicitly armed Home / Farm Guard Mode.
- On-device distress acoustics and enrolled-speaker allowlist matching.
- Short in-memory pre-trigger audio buffer (12 seconds); no continuous raw-audio upload.
- SOS-triggered audio/video evidence capture, encrypted local storage and resumable object-storage upload.
- Push/SMS notifications to trusted circles and configured armed-response providers.
- One-tap emergency calling: South Africa 10111 (police), 10177 (ambulance), 112 (mobile emergency).
- Device registration, geofences, audit logs, rate limiting and one-time 401 refresh retry.

## Safety and privacy rules

1. Guard Mode is off by default and only listens after an explicit user action.
2. Display a persistent armed indicator and provide an immediate disarm control.
3. Request microphone/camera/location permissions with clear explanations.
4. Voiceprints are enrolled and compared on-device; do not upload raw enrollment samples.
5. Unknown voice alone is not proof of an attack. Use corroborating distress/intrusion signals and a short 5–8 second local confirmation window, unless distress persists or the user confirms immediately.
6. Do not claim police/ambulance dispatch unless a supported, verified integration exists. Default to configured security-control-room webhook plus visible dial actions.
7. Evidence is private to authorized incident/workspace members, encrypted in transit and at rest, hash-verified and subject to retention/deletion controls.

## Repository layout

- `backend/`: TypeScript API, incident state transitions, notification and evidence services.
- `database/`: PostgreSQL/PostGIS migrations.
- `android/`: Android/Kotlin client.
- `ios/`: iOS/Swift client.
- `docs/`: architecture, API and operational runbooks.

## Current state

This is the initial project foundation. Production deployment still requires provisioned secrets, database, object storage, push credentials, security-provider endpoint, mobile signing identities, device testing and independent security/privacy review. Never use this project for live emergency reliance until those checks pass.

## Development

See `backend/README.md`, `database/README.md`, `docs/API.md` and `docs/DEPLOYMENT.md`. A Docker Compose setup is included for a local API/database smoke test.

## Build status (15 Dec 2026)

- Backend TypeScript build: passing in GitHub Actions.
- Android app: native project builds successfully in GitHub Actions with unit tests. The debug APK includes explicit Guard Mode, a 12-second in-memory PCM buffer, pre-trigger WAV snapshot, post-trigger M4A audio capture, South African emergency dialer shortcuts, email/password registration and sign-in, Android Keystore-encrypted access/refresh-token storage, family workspace creation, server-synced Guard Mode, manual SOS API submission, and FCM token registration after sign-in. The API URL must be supplied by the deployment operator.
- iOS: Swift core ring buffer package and XCTest suite committed; native app shell and signed build are not yet complete.
- Firebase Android client configuration and FCM message receiver are included. Live push delivery is not verified: the deployed API, Firebase Admin service-account secret, registered device, and physical-phone notification test are still required.
- Backend CI now runs PostgreSQL/PostGIS integration tests covering registration, login, duplicate-account rejection, workspace creation, Guard Mode settings, FCM token registration, workspace invites and access control, consent, manual SOS, unknown-voice dispatch safety, and refresh-token replay protection.
- SMS delivery, object-storage uploads, voice/distress ML models, provider dispatch, production hosting, and iOS app shell remain incomplete.
