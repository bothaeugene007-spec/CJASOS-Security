# CJASOS Security architecture

## Runtime components

1. Mobile clients (Android Kotlin / iOS Swift)
   - Authenticated API client with single-flight refresh and exactly one retry after HTTP 401.
   - Guard Mode lifecycle: explicit arm/disarm, visible armed state, permissions and local status.
   - Voice activity detection, distress/acoustic classification and enrolled voiceprint comparison on-device.
   - 12-second rolling PCM ring buffer in memory while armed.
   - On SOS: persist pre-trigger WAV, begin post-trigger audio and optional video, calculate SHA-256, queue resumable uploads.
2. API (TypeScript / Express)
   - JWT access/rotating refresh tokens, workspace membership authorization and rate limiting.
   - Incident state machine and transactional dispatch outbox.
   - Signed security-provider webhooks and push/SMS fan-out.
   - Evidence upload authorization and completion/hash verification.
3. PostgreSQL + PostGIS
   - Users, workspaces, members, consent audit, incidents, evidence, voiceprint metadata, device tokens, geofences and dispatch outbox.
4. Object storage
   - Private bucket; short-lived pre-signed uploads/downloads; no public evidence URLs.

## Guard Mode decision flow

- Arm explicitly; require permission checks and show persistent OS-visible foreground status.
- Run local VAD before voice embedding extraction. Keep enrollment samples and voice embeddings on-device.
- Compare a speech embedding to the enrolled trusted-speaker allowlist.
- Unknown voice is a signal, not an automatic conclusion. Fuse it with distress cues, impact/glass-break events, geofence/perimeter conditions or time rules.
- Default external-dispatch guardrail: two corroborating signals or a 5–8 second local countdown. Allow immediate escalation when the user taps Confirm Threat Now or sustained high-confidence distress is detected.
- On trigger, call the authenticated auto-voice-trigger endpoint, flush the audio ring buffer, start ongoing capture, attach location if permitted, and enqueue circle/security notifications.
- Public emergency services are exposed as one-tap dial actions; do not represent them as automatically dispatched absent a verified provider/API agreement.

## Privacy and platform limits

- Android microphone/camera use must comply with current foreground-service and runtime-permission requirements; declare only the service types actually used. Video starts on SOS, not as a continuous 24/7 buffer.
- iOS background capture is constrained by system policy. The app must not promise covert or uninterrupted background recording. Use supported session/background behavior and clearly visible indicators.
- Encrypt local evidence, restrict access, upload resumably, verify SHA-256 and enforce retention/deletion.
- Every workspace member controls live sharing and SOS-alert consent; invitations default live sharing off.

## Release gates

- Unit/integration tests for incident transitions, refresh rotation, authorization, false-alarm guardrails, evidence integrity and dispatch retries.
- Physical-device tests across supported Android/iOS versions, including permission denial, app termination, network loss, battery saver and camera/mic contention.
- Penetration test, privacy impact assessment, legal review and armed-response provider verification.
- Never advertise automatic police/ambulance dispatch until the integration is formally supported and tested.