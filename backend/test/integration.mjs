import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { readFile } from "node:fs/promises";
import { Pool } from "pg";

const baseUrl = process.env.TEST_API_URL || "http://127.0.0.1:8080";
const pool = new Pool({ connectionString: process.env.DATABASE_URL });
const api = async (path, { method = "GET", token, body } = {}) => {
  const response = await fetch(baseUrl + path, {
    method,
    headers: {
      ...(token ? { authorization: `Bearer ${token}` } : {}),
      ...(body ? { "content-type": "application/json" } : {})
    },
    ...(body ? { body: JSON.stringify(body) } : {})
  });
  const text = await response.text();
  return { status: response.status, body: text ? JSON.parse(text) : null };
};

const applyMigrations = async () => {
  for (const file of ["../../database/001_initial_safety_schema.sql", "../../database/002_guard_and_dispatch_audit.sql"]) {
    await pool.query(await readFile(new URL(file, import.meta.url), "utf8"));
  }
};

const waitForApi = async (child) => {
  for (let attempt = 0; attempt < 40; attempt++) {
    if (child.exitCode !== null) throw new Error("API process exited before health check.");
    try {
      const health = await api("/health");
      if (health.status === 200 && health.body.database === "connected") return;
    } catch { /* API is still starting. */ }
    await new Promise(resolve => setTimeout(resolve, 500));
  }
  throw new Error("API did not become healthy within 20 seconds.");
};

let child;
try {
  await applyMigrations();
  child = spawn("node", ["dist/server.js"], {
    env: process.env,
    stdio: ["ignore", "inherit", "inherit"]
  });
  await waitForApi(child);

  const suffix = `${Date.now()}-${Math.random().toString(16).slice(2)}`;
  const email = `owner-${suffix}@example.test`;
  const password = "CJASOS-test-password-2026";
  const registered = await api("/v1/auth/register", {
    method: "POST",
    body: { email, password, display_name: "CI Owner" }
  });
  assert.equal(registered.status, 201, "registration should succeed");
  assert.equal(registered.body.user.email, email);
  const ownerToken = registered.body.access_token;
  const ownerRefresh = registered.body.refresh_token;

  assert.equal((await api("/v1/auth/register", {
    method: "POST", body: { email, password, display_name: "Duplicate" }
  })).status, 409, "duplicate email should be rejected");

  const login = await api("/v1/auth/login", { method: "POST", body: { email, password } });
  assert.equal(login.status, 200, "login should succeed");
  assert.ok(login.body.access_token);
  assert.equal((await api("/v1/auth/login", {
    method: "POST", body: { email, password: "incorrect-password" }
  })).status, 401, "incorrect password should be rejected");

  const workspace = await api("/v1/workspaces", {
    method: "POST", token: ownerToken, body: { name: "CI Family", workspace_type: "family" }
  });
  assert.equal(workspace.status, 201, "workspace creation should succeed");
  const workspaceId = workspace.body.workspace.id;

  const guard = await api(`/v1/workspaces/${workspaceId}/guard-mode`, {
    method: "PATCH", token: ownerToken, body: { armed: true, auto_record_mode: "audio_only" }
  });
  assert.equal(guard.status, 200);
  assert.equal(guard.body.guard_mode_armed, true);

  const device = await api("/v1/devices/tokens", {
    method: "POST", token: ownerToken,
    body: { platform: "android", provider: "fcm", token: `fcm-test-token-${suffix}-12345678901234567890` }
  });
  assert.equal(device.status, 201, "valid FCM device token should register");
  assert.equal((await api("/v1/devices/tokens", {
    method: "POST", token: ownerToken,
    body: { platform: "android", provider: "apns", token: `bad-provider-token-${suffix}-12345678901234567890` }
  })).status, 400, "platform/provider mismatch should be rejected");

  const secondEmail = `member-${suffix}@example.test`;
  const second = await api("/v1/auth/register", {
    method: "POST", body: { email: secondEmail, password, display_name: "CI Member" }
  });
  assert.equal(second.status, 201);
  const memberToken = second.body.access_token;
  assert.equal((await api(`/v1/workspaces/${workspaceId}/incidents`, { token: memberToken })).status, 403,
    "non-members must not read workspace incidents");

  const invite = await api(`/v1/workspaces/${workspaceId}/invites`, {
    method: "POST", token: ownerToken, body: { invited_email: secondEmail, role: "member" }
  });
  assert.equal(invite.status, 201, "workspace owner should create invite");
  const accepted = await api("/v1/invites/accept", {
    method: "POST", token: memberToken, body: { invite_token: invite.body.invite_token }
  });
  assert.equal(accepted.status, 200);
  assert.equal(accepted.body.joined, true);
  assert.equal((await api(`/v1/workspaces/${workspaceId}/incidents`, { token: memberToken })).status, 200,
    "accepted members should access workspace incidents");

  const sos = await api(`/v1/workspaces/${workspaceId}/incidents/sos`, {
    method: "POST", token: ownerToken, body: { note: "CI manual SOS" }
  });
  assert.equal(sos.status, 202, "manual SOS should be accepted");
  assert.equal(sos.body.notifications_queued, true);
  const incidentId = sos.body.incident.id;

  const locationWithoutConsent = await api(`/v1/workspaces/${workspaceId}/incidents/${incidentId}/location`, {
    method: "PATCH", token: ownerToken, body: { lat: -25.7461, lon: 28.1881 }
  });
  assert.equal(locationWithoutConsent.status, 403, "GPS updates must be blocked without explicit consent");

  const locationConsent = await api(`/v1/workspaces/${workspaceId}/consent`, {
    method: "PATCH", token: ownerToken,
    body: { live_share_enabled: true, share_until: null, sos_alerts_enabled: true }
  });
  assert.equal(locationConsent.status, 200);
  assert.equal(locationConsent.body.live_share_enabled, true);

  const locationUpdate = await api(`/v1/workspaces/${workspaceId}/incidents/${incidentId}/location`, {
    method: "PATCH", token: ownerToken, body: { lat: -25.7461, lon: 28.1881 }
  });
  assert.equal(locationUpdate.status, 200, "consented incident owner should update active incident location");

  const memberLocationConsent = await api(`/v1/workspaces/${workspaceId}/consent`, {
    method: "PATCH", token: memberToken,
    body: { live_share_enabled: true, share_until: null, sos_alerts_enabled: true }
  });
  assert.equal(memberLocationConsent.status, 200);
  const memberCannotOverwrite = await api(`/v1/workspaces/${workspaceId}/incidents/${incidentId}/location`, {
    method: "PATCH", token: memberToken, body: { lat: -26.2041, lon: 28.0473 }
  });
  assert.equal(memberCannotOverwrite.status, 404, "members must not overwrite another user's incident location");

  const locationRevoked = await api(`/v1/workspaces/${workspaceId}/consent`, {
    method: "PATCH", token: ownerToken,
    body: { live_share_enabled: false, share_until: null, sos_alerts_enabled: true }
  });
  assert.equal(locationRevoked.status, 200);
  const locationAfterRevocation = await api(`/v1/workspaces/${workspaceId}/incidents/${incidentId}/location`, {
    method: "PATCH", token: ownerToken, body: { lat: -25.7461, lon: 28.1881 }
  });
  assert.equal(locationAfterRevocation.status, 403, "GPS updates must stop immediately after consent is revoked");
  const incidentsAfterRevocation = await api(`/v1/workspaces/${workspaceId}/incidents`, { token: ownerToken });
  const revokedIncident = incidentsAfterRevocation.body.incidents.find(item => item.id === incidentId);
  assert.equal(revokedIncident.latitude, null, "revoked location must no longer be visible in incident listings");
  assert.equal(revokedIncident.longitude, null, "revoked location must no longer be visible in incident listings");
  await api(`/v1/workspaces/${workspaceId}/consent`, {
    method: "PATCH", token: memberToken,
    body: { live_share_enabled: false, share_until: null, sos_alerts_enabled: true }
  });

  const autoVoice = await api(`/v1/workspaces/${workspaceId}/incidents/auto-voice-trigger`, {
    method: "POST", token: ownerToken,
    body: { reason: "unknown_voice", confidence: 0.98, corroborating_signals: [] }
  });
  assert.equal(autoVoice.status, 202);
  assert.equal(autoVoice.body.state, "countdown", "unknown voice alone must not request dispatch");

  const consent = await api(`/v1/workspaces/${workspaceId}/consent`, {
    method: "PATCH", token: memberToken,
    body: { live_share_enabled: false, share_until: null, sos_alerts_enabled: true }
  });
  assert.equal(consent.status, 200);
  assert.equal(consent.body.live_share_enabled, false);

  const refreshed = await api("/v1/auth/refresh", {
    method: "POST", body: { refresh_token: ownerRefresh }
  });
  assert.equal(refreshed.status, 200, "refresh token should rotate");
  assert.ok(refreshed.body.refresh_token);
  assert.equal((await api("/v1/auth/refresh", {
    method: "POST", body: { refresh_token: ownerRefresh }
  })).status, 401, "reusing a rotated refresh token must be rejected");

  console.log("CJASOS backend integration tests passed: health, registration, login, duplicate account, workspace, guard mode, device tokens, invite consent, access control, manual SOS, unknown-voice safety gate and refresh-token replay protection.");
} finally {
  if (child && child.exitCode === null) child.kill("SIGTERM");
  await pool.end();
}
