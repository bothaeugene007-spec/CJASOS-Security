# API reference (starter)

Base path: `/v1`. All endpoints except registration, login, refresh, health and invite acceptance require `Authorization: Bearer <access_token>`.

## Authentication

- `POST /auth/register` — `{ email, password, display_name? }`; password minimum 12 characters.
- `POST /auth/login` — `{ email, password }`; returns access and rotating refresh tokens.
- `POST /auth/refresh` — `{ refresh_token }`; rotates refresh token; reuse revokes the token family.
- `POST /auth/logout` — authenticated; `{ refresh_token }`; revokes that session token.

## Workspaces and consent

- `POST /workspaces` — `{ name, workspace_type: family|business|household|farm }`.
- `POST /workspaces/:workspaceId/invites` — owner/admin only; `{ invited_email, role? }`. Returns a one-time token; delivery is not wired.
- `POST /invites/accept` — `{ invite_token }`; authenticated email must match the invite.
- `PATCH /workspaces/:workspaceId/consent` — `{ live_share_enabled, share_until?, sos_alerts_enabled }`; writes an audit event.
- `POST /devices/tokens` — `{ platform, provider, token }`.
- `DELETE /devices/tokens` — `{ token }`.

## Incidents and evidence

- `POST /workspaces/:workspaceId/incidents/auto-voice-trigger` — `{ reason, confidence, lat?, lon?, corroborating_signals?, immediate_dispatch? }`. Opens/reuses a countdown incident. Two corroborating signals or an explicit immediate confirmation move it to dispatch_requested. Unknown voice alone does not dispatch.
- `POST /workspaces/:workspaceId/incidents/:incidentId/confirm` — confirms the threat and requests dispatch state.
- `POST /workspaces/:workspaceId/incidents/:incidentId/cancel` — cancels a pending/active incident.
- `GET /workspaces/:workspaceId/incidents` — latest 100 incidents.
- `PATCH /workspaces/:workspaceId/incidents/:incidentId/location` — `{ lat, lon }`; updates an active incident created by the authenticated member only while their live-location consent is enabled and not expired. Incident listings hide its stored coordinates after consent is revoked. Returns 403 when consent is off and 404 when the incident is no longer active.
- `POST /workspaces/:workspaceId/incidents/:incidentId/evidence` — registers already-uploaded private object metadata: `{ media_kind, capture_trigger, storage_uri, sha256_hex, duration_sec }`. The API does not yet issue signed upload URLs or transfer files.

## Not connected yet

FCM/APNs delivery, SMS, object-storage signed upload URLs, the dispatch outbox worker, verified armed-response webhooks, ML distress detection and speaker embedding model integration. No automatic police or ambulance dispatch is implemented.
