import "dotenv/config";
import express, { Request, Response, NextFunction } from "express";
import helmet from "helmet";
import cors from "cors";
import jwt from "jsonwebtoken";
import { Pool } from "pg";
import { randomBytes, scrypt as scryptCb, timingSafeEqual, createHash } from "node:crypto";
import { promisify } from "node:util";
import { z } from "zod";

const scrypt = promisify(scryptCb);
const app = express();
const pool = new Pool({ connectionString: process.env.DATABASE_URL, ssl: process.env.DATABASE_SSL === "true" ? { rejectUnauthorized: process.env.DATABASE_SSL_REJECT_UNAUTHORIZED !== "false" } : undefined });
const port = Number(process.env.PORT || 8080);
const accessSecret = process.env.JWT_ACCESS_SECRET;
const refreshSecret = process.env.JWT_REFRESH_SECRET;
if (!accessSecret || accessSecret.length < 32 || !refreshSecret || refreshSecret.length < 32) {
  throw new Error("JWT_ACCESS_SECRET and JWT_REFRESH_SECRET must each be at least 32 characters.");
}
app.disable("x-powered-by");
app.use(helmet());
app.use(cors({ origin: (process.env.CORS_ORIGIN || "").split(",").filter(Boolean), credentials: true }));
app.use(express.json({ limit: "256kb" }));

type AuthedRequest = Request & { userId?: string };
const hash = (v: string) => createHash("sha256").update(v).digest("hex");
async function passwordHash(password: string) {
  const salt = randomBytes(16).toString("hex");
  const derived = (await scrypt(password, salt, 64)) as Buffer;
  return `scrypt$${salt}$${derived.toString("hex")}`;
}
async function verifyPassword(password: string, stored: string) {
  const [scheme, salt, digest] = stored.split("$");
  if (scheme !== "scrypt" || !salt || !digest) return false;
  const actual = (await scrypt(password, salt, 64)) as Buffer;
  const expected = Buffer.from(digest, "hex");
  return expected.length === actual.length && timingSafeEqual(expected, actual);
}
function issueAccess(userId: string) {
  return jwt.sign({ sub: userId }, accessSecret!, { expiresIn: Number(process.env.ACCESS_TOKEN_TTL_SECONDS || 900) });
}
function auth(req: AuthedRequest, res: Response, next: NextFunction) {
  const token = req.headers.authorization?.replace(/^Bearer\s+/i, "");
  if (!token) return res.status(401).json({ error: "unauthorized" });
  try {
    const claims = jwt.verify(token, accessSecret!) as jwt.JwtPayload;
    if (!claims.sub) return res.status(401).json({ error: "unauthorized" });
    req.userId = claims.sub;
    next();
  } catch { return res.status(401).json({ error: "unauthorized" }); }
}
async function requireMember(req: AuthedRequest, res: Response, next: NextFunction) {
  try {
    const found = await pool.query("SELECT 1 FROM workspace_members WHERE workspace_id=$1 AND user_id=$2", [req.params.workspaceId, req.userId]);
    if (!found.rowCount) return res.status(403).json({ error: "workspace_access_denied" });
    next();
  } catch (e) { next(e); }
}
app.get("/health", async (_req, res) => {
  try { await pool.query("SELECT 1"); res.json({ status: "ok", database: "connected" }); }
  catch { res.status(503).json({ status: "degraded", database: "unavailable" }); }
});

const credentials = z.object({ email: z.string().email().max(254), password: z.string().min(12).max(128), display_name: z.string().min(1).max(100).optional() });
app.post("/v1/auth/register", async (req, res, next) => {
  try {
    const input = credentials.parse(req.body);
    const stored = await passwordHash(input.password);
    const created = await pool.query("INSERT INTO users(email,display_name,password_hash) VALUES(lower($1),$2,$3) RETURNING id,email,display_name", [input.email,input.display_name || input.email,stored]);
    const user = created.rows[0];
    const refreshToken = randomBytes(48).toString("base64url");
    const familyId = randomBytes(16).toString("hex");
    const days = Number(process.env.REFRESH_TOKEN_TTL_DAYS || 30);
    await pool.query("INSERT INTO refresh_tokens(family_id,user_id,token_hash,expires_at) VALUES($1,$2,$3,now()+make_interval(days => $4::int))", [familyId,user.id,hash(refreshToken),days]);
    res.status(201).json({ user, access_token: issueAccess(user.id), refresh_token: refreshToken, token_type: "Bearer" });
  } catch (e: any) { if (e?.code === "23505") return res.status(409).json({ error: "email_already_registered" }); next(e); }
});
app.post("/v1/auth/login", async (req, res, next) => {
  try {
    const input = z.object({ email: z.string().email(), password: z.string().min(1) }).parse(req.body);
    const guardKey = hash("login:" + input.email.toLowerCase());
    const guard = await pool.query("SELECT locked_until FROM login_attempt_guard WHERE guard_key=$1",[guardKey]);
    if (guard.rows[0]?.locked_until && new Date(guard.rows[0].locked_until) > new Date()) {
      return res.status(429).json({ error:"login_temporarily_locked" });
    }
    const found = await pool.query("SELECT id,email,display_name,password_hash FROM users WHERE email=lower($1)", [input.email]);
    const user = found.rows[0];
    if (!user?.password_hash || !(await verifyPassword(input.password,user.password_hash))) {
      await pool.query(
        "INSERT INTO login_attempt_guard(guard_key,failed_attempts,locked_until,updated_at) VALUES($1,1,NULL,now()) ON CONFLICT(guard_key) DO UPDATE SET failed_attempts=login_attempt_guard.failed_attempts+1,locked_until=CASE WHEN login_attempt_guard.failed_attempts+1>=5 THEN now()+interval '15 minutes' ELSE login_attempt_guard.locked_until END,updated_at=now()",
        [guardKey]
      );
      return res.status(401).json({ error: "invalid_credentials" });
    }
    await pool.query("DELETE FROM login_attempt_guard WHERE guard_key=$1",[guardKey]);
    const raw = randomBytes(48).toString("base64url");
    const familyId = randomBytes(16).toString("hex");
    const days = Number(process.env.REFRESH_TOKEN_TTL_DAYS || 30);
    await pool.query("INSERT INTO refresh_tokens(family_id,user_id,token_hash,expires_at) VALUES($1,$2,$3,now()+make_interval(days => $4::int))", [familyId,user.id,hash(raw),days]);
    res.json({ user: { id:user.id,email:user.email,display_name:user.display_name }, access_token: issueAccess(user.id), refresh_token: raw, token_type:"Bearer" });
  } catch (e) { next(e); }
});
app.post("/v1/auth/refresh", async (req, res, next) => {
  const token = z.object({ refresh_token: z.string().min(20) }).safeParse(req.body?.refresh_token ? req.body : {});
  if (!token.success) return res.status(400).json({ error:"invalid_refresh_request" });
  const client = await pool.connect();
  try {
    await client.query("BEGIN");
    const current = await client.query("SELECT * FROM refresh_tokens WHERE token_hash=$1 FOR UPDATE", [hash(token.data.refresh_token)]);
    const row = current.rows[0];
    if (!row || row.revoked_at || row.expires_at < new Date() || row.used_at) {
      if (row?.family_id) await client.query("UPDATE refresh_tokens SET revoked_at=now() WHERE family_id=$1 AND revoked_at IS NULL", [row.family_id]);
      await client.query("COMMIT");
      return res.status(401).json({ error:"session_expired_or_revoked" });
    }
    const nextRaw = randomBytes(48).toString("base64url");
    const inserted = await client.query("INSERT INTO refresh_tokens(family_id,user_id,token_hash,expires_at) VALUES($1,$2,$3,now()+make_interval(days => $4::int)) RETURNING id", [row.family_id,row.user_id,hash(nextRaw),Number(process.env.REFRESH_TOKEN_TTL_DAYS || 30)]);
    await client.query("UPDATE refresh_tokens SET used_at=now(),replaced_by_id=$2 WHERE id=$1", [row.id,inserted.rows[0].id]);
    await client.query("COMMIT");
    res.json({ access_token:issueAccess(row.user_id),refresh_token:nextRaw,token_type:"Bearer" });
  } catch (e) { await client.query("ROLLBACK"); next(e); } finally { client.release(); }
});
app.post("/v1/workspaces", auth, async (req: AuthedRequest,res,next) => {
  const parsed = z.object({ name:z.string().min(1).max(120), workspace_type:z.enum(["family","business","household","farm"]) }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error:"invalid_workspace" });
  const client = await pool.connect();
  try {
    await client.query("BEGIN");
    const w = await client.query("INSERT INTO workspaces(name,workspace_type,created_by) VALUES($1,$2,$3) RETURNING *",[parsed.data.name,parsed.data.workspace_type,req.userId]);
    await client.query("INSERT INTO workspace_members(workspace_id,user_id,role) VALUES($1,$2,'owner')",[w.rows[0].id,req.userId]);
    await client.query("COMMIT"); res.status(201).json({ workspace:w.rows[0] });
  } catch(e) { await client.query("ROLLBACK"); next(e); } finally { client.release(); }
});

app.patch("/v1/workspaces/:workspaceId/guard-mode", auth, requireMember, async (req: AuthedRequest,res,next) => {
  const parsed = z.object({ armed:z.boolean(), auto_record_mode:z.enum(["audio_only","audio_and_video"]).default("audio_and_video") }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error:"invalid_guard_mode_settings" });
  try {
    await pool.query("UPDATE workspace_members SET guard_mode_armed=$3,guard_armed_at=CASE WHEN $3 THEN now() ELSE NULL END,auto_record_mode=$4 WHERE workspace_id=$1 AND user_id=$2",[req.params.workspaceId,req.userId,parsed.data.armed,parsed.data.auto_record_mode]);
    await pool.query("INSERT INTO workspace_guard_events(workspace_id,user_id,armed,auto_record_mode) VALUES($1,$2,$3,$4)",[req.params.workspaceId,req.userId,parsed.data.armed,parsed.data.auto_record_mode]);
    res.json({ guard_mode_armed:parsed.data.armed,auto_record_mode:parsed.data.auto_record_mode });
  } catch(e) { next(e); }
});
app.post("/v1/workspaces/:workspaceId/incidents/sos", auth, requireMember, async (req: AuthedRequest,res,next) => {
  const parsed = z.object({ lat:z.number().min(-90).max(90).optional(),lon:z.number().min(-180).max(180).optional(),note:z.string().max(500).optional() }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error:"invalid_sos_payload" });
  const client=await pool.connect();
  try {
    await client.query("BEGIN");
    const created=await client.query(
      "INSERT INTO safety_incidents(workspace_id,triggered_by_user,trigger_type,state,initial_location,latest_location,escalation_tier) VALUES($1,$2,'manual_sos','active_sos',CASE WHEN $3::float8 IS NULL THEN NULL ELSE ST_SetSRID(ST_MakePoint($4,$3),4326)::geography END,CASE WHEN $3::float8 IS NULL THEN NULL ELSE ST_SetSRID(ST_MakePoint($4,$3),4326)::geography END,2) RETURNING id,state,opened_at",
      [req.params.workspaceId,req.userId,parsed.data.lat ?? null,parsed.data.lon ?? null]
    );
    const payload={event:"manual_sos",note:parsed.data.note || null,location:parsed.data.lat === undefined ? null : {lat:parsed.data.lat,lon:parsed.data.lon}};
    await client.query("INSERT INTO dispatch_outbox(workspace_id,incident_id,event_type,payload) VALUES($1,$2,'circle_notify',$3),($1,$2,'external_dispatch_webhook',$3)",[req.params.workspaceId,created.rows[0].id,payload]);
    await client.query("COMMIT");
    res.status(202).json({ incident:created.rows[0],notifications_queued:true,external_provider_delivery_pending:true,note:"SOS recorded. Delivery depends on the notification worker and configured provider credentials." });
  } catch(e) { await client.query("ROLLBACK"); next(e); } finally { client.release(); }
});
app.patch("/v1/workspaces/:workspaceId/incidents/:incidentId/location", auth, requireMember, async (req: AuthedRequest,res,next) => {
  const parsed=z.object({lat:z.number().min(-90).max(90),lon:z.number().min(-180).max(180)}).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({error:"invalid_location"});
  try {
    // Consent is checked in the UPDATE itself to prevent a stale client from sending after revocation.
    const updated=await pool.query(
      "UPDATE safety_incidents si SET latest_location=ST_SetSRID(ST_MakePoint($3,$4),4326)::geography,updated_at=now() WHERE si.id=$1 AND si.workspace_id=$2 AND si.state IN ('countdown','active_sos','dispatch_requested') AND si.triggered_by_user=$5 AND EXISTS (SELECT 1 FROM workspace_members wm WHERE wm.workspace_id=si.workspace_id AND wm.user_id=$5 AND wm.live_share_enabled=TRUE AND (wm.share_until IS NULL OR wm.share_until>now())) RETURNING si.id,si.updated_at",
      [req.params.incidentId,req.params.workspaceId,parsed.data.lon,parsed.data.lat,req.userId]
    );
    if (!updated.rowCount) {
      const consent=await pool.query(
        "SELECT live_share_enabled,share_until FROM workspace_members WHERE workspace_id=$1 AND user_id=$2",
        [req.params.workspaceId,req.userId]
      );
      const row=consent.rows[0];
      if (!row?.live_share_enabled || (row.share_until && new Date(row.share_until).getTime() <= Date.now())) {
        return res.status(403).json({error:"live_location_consent_required"});
      }
      return res.status(404).json({error:"active_incident_not_found"});
    }
    res.json({incident:updated.rows[0]});
  } catch(e) { next(e); }
});

app.post("/v1/devices/tokens", auth, async (req: AuthedRequest,res,next) => {
  const parsed = z.object({ platform:z.enum(["android","ios"]),provider:z.enum(["fcm","apns"]),token:z.string().min(20).max(4096) }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error:"invalid_device_token" });
  if ((parsed.data.platform === "android" && parsed.data.provider !== "fcm") || (parsed.data.platform === "ios" && parsed.data.provider !== "apns")) {
    return res.status(400).json({ error:"platform_provider_mismatch" });
  }
  try {
    const result = await pool.query(
      "INSERT INTO user_device_tokens(user_id,platform,provider,token,is_active,last_seen_at) VALUES($1,$2,$3,$4,TRUE,now()) ON CONFLICT(token) DO UPDATE SET user_id=EXCLUDED.user_id,platform=EXCLUDED.platform,provider=EXCLUDED.provider,is_active=TRUE,last_seen_at=now() RETURNING id,platform,provider,is_active",
      [req.userId,parsed.data.platform,parsed.data.provider,parsed.data.token]
    );
    res.status(201).json({ device:result.rows[0] });
  } catch(e) { next(e); }
});
app.delete("/v1/devices/tokens", auth, async (req: AuthedRequest,res,next) => {
  const parsed = z.object({ token:z.string().min(20).max(4096) }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error:"invalid_device_token" });
  try {
    await pool.query("UPDATE user_device_tokens SET is_active=FALSE WHERE user_id=$1 AND token=$2",[req.userId,parsed.data.token]);
    res.status(204).end();
  } catch(e) { next(e); }
});
app.get("/v1/workspaces/:workspaceId/incidents", auth, requireMember, async (req: AuthedRequest,res,next) => {
  try {
    const result = await pool.query(
      "SELECT si.id,si.trigger_type,si.state,si.escalation_tier,si.opened_at,si.updated_at,si.resolved_at,CASE WHEN wm.live_share_enabled=TRUE AND (wm.share_until IS NULL OR wm.share_until>now()) THEN ST_Y(si.latest_location::geometry) ELSE NULL END AS latitude,CASE WHEN wm.live_share_enabled=TRUE AND (wm.share_until IS NULL OR wm.share_until>now()) THEN ST_X(si.latest_location::geometry) ELSE NULL END AS longitude FROM safety_incidents si LEFT JOIN workspace_members wm ON wm.workspace_id=si.workspace_id AND wm.user_id=si.triggered_by_user WHERE si.workspace_id=$1 ORDER BY si.opened_at DESC LIMIT 100",
      [req.params.workspaceId]
    );
    res.json({ incidents:result.rows });
  } catch(e) { next(e); }
});
app.post("/v1/workspaces/:workspaceId/incidents/auto-voice-trigger", auth, requireMember, async (req: AuthedRequest,res,next) => {
  const parsed = z.object({ reason:z.enum(["distress_voice","unknown_voice"]), confidence:z.number().min(0).max(1), lat:z.number().min(-90).max(90).optional(), lon:z.number().min(-180).max(180).optional(), corroborating_signals:z.array(z.string().max(64)).max(10).default([]), immediate_dispatch:z.boolean().default(false) }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error:"invalid_trigger_payload" });
  const {reason,confidence,lat,lon,corroborating_signals,immediate_dispatch} = parsed.data;
  // Unknown speaker alone must never trigger an external dispatch.
  const dispatch = corroborating_signals.length >= 2 || (reason === "distress_voice" && immediate_dispatch);
  const client = await pool.connect();
  try {
    await client.query("BEGIN");
    const existing = await client.query("SELECT id,state FROM safety_incidents WHERE workspace_id=$1 AND triggered_by_user=$2 AND state IN ('countdown','active_sos','dispatch_requested') ORDER BY opened_at DESC LIMIT 1 FOR UPDATE",[req.params.workspaceId,req.userId]);
    let incidentId: string;
    if (existing.rows[0]) incidentId = existing.rows[0].id;
    else {
      const created = await client.query("INSERT INTO safety_incidents(workspace_id,triggered_by_user,trigger_type,state,initial_location,latest_location,escalation_tier) VALUES($1,$2,$3,'countdown',CASE WHEN $4::float8 IS NULL THEN NULL ELSE ST_SetSRID(ST_MakePoint($5,$4),4326)::geography END,CASE WHEN $4::float8 IS NULL THEN NULL ELSE ST_SetSRID(ST_MakePoint($5,$4),4326)::geography END,1) RETURNING id",[req.params.workspaceId,req.userId,reason,lat ?? null,lon ?? null]);
      incidentId = created.rows[0].id;
    }
    await client.query("INSERT INTO dispatch_outbox(workspace_id,incident_id,event_type,payload) VALUES($1,$2,'circle_notify',$3)",[req.params.workspaceId,incidentId,{reason,confidence,corroborating_signals,location:lat === undefined ? null : {lat,lon}}]);
    if (dispatch) {
      await client.query("UPDATE safety_incidents SET state='dispatch_requested',escalation_tier=2,updated_at=now() WHERE id=$1",[incidentId]);
      await client.query("INSERT INTO dispatch_outbox(workspace_id,incident_id,event_type,payload) VALUES($1,$2,'external_dispatch_webhook',$3)",[req.params.workspaceId,incidentId,{reason,confidence,corroborating_signals,location:lat === undefined ? null : {lat,lon}}]);
    }
    await client.query("COMMIT");
    res.status(202).json({ incident_id:incidentId,state:dispatch ? "dispatch_requested" : "countdown",external_dispatch_queued:false,note:"Circle notification queued. Security-provider dispatch is not enabled until a verified provider is configured." });
  } catch(e) { await client.query("ROLLBACK"); next(e); } finally { client.release(); }
});


app.post("/v1/auth/logout", auth, async (req: AuthedRequest,res,next) => {
  const parsed = z.object({ refresh_token:z.string().min(20) }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error:"invalid_logout_request" });
  try {
    await pool.query("UPDATE refresh_tokens SET revoked_at=now() WHERE user_id=$1 AND token_hash=$2 AND revoked_at IS NULL",[req.userId,hash(parsed.data.refresh_token)]);
    res.status(204).end();
  } catch(e) { next(e); }
});
app.post("/v1/workspaces/:workspaceId/invites", auth, requireMember, async (req: AuthedRequest,res,next) => {
  const parsed = z.object({ invited_email:z.string().email().max(254), role:z.enum(["admin","member"]).default("member") }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error:"invalid_invite" });
  try {
    const roleCheck = await pool.query("SELECT role FROM workspace_members WHERE workspace_id=$1 AND user_id=$2",[req.params.workspaceId,req.userId]);
    if (!["owner","admin"].includes(roleCheck.rows[0]?.role)) return res.status(403).json({ error:"workspace_admin_required" });
    const raw = randomBytes(32).toString("base64url");
    const invite = await pool.query("INSERT INTO workspace_invites(workspace_id,invited_email,role,invite_token_hash,expires_at) VALUES($1,lower($2),$3,$4,now()+interval '7 days') RETURNING id,invited_email,role,expires_at",[req.params.workspaceId,parsed.data.invited_email,parsed.data.role,hash(raw)]);
    res.status(201).json({ invite:invite.rows[0],invite_token:raw,note:"Share this one-time token privately. Email/SMS delivery is not configured yet." });
  } catch(e) { next(e); }
});
app.post("/v1/invites/accept", auth, async (req: AuthedRequest,res,next) => {
  const parsed = z.object({ invite_token:z.string().min(20) }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error:"invalid_invite_token" });
  const client = await pool.connect();
  try {
    await client.query("BEGIN");
    const invite = await client.query("SELECT * FROM workspace_invites WHERE invite_token_hash=$1 AND accepted_at IS NULL AND expires_at>now() FOR UPDATE",[hash(parsed.data.invite_token)]);
    if (!invite.rows[0]) { await client.query("ROLLBACK"); return res.status(404).json({ error:"invite_invalid_or_expired" }); }
    const email = await client.query("SELECT email FROM users WHERE id=$1",[req.userId]);
    if (email.rows[0]?.email?.toLowerCase() !== invite.rows[0].invited_email.toLowerCase()) {
      await client.query("ROLLBACK"); return res.status(403).json({ error:"invite_email_mismatch" });
    }
    await client.query("INSERT INTO workspace_members(workspace_id,user_id,role) VALUES($1,$2,$3) ON CONFLICT(workspace_id,user_id) DO NOTHING",[invite.rows[0].workspace_id,req.userId,invite.rows[0].role]);
    await client.query("UPDATE workspace_invites SET accepted_at=now() WHERE id=$1",[invite.rows[0].id]);
    await client.query("COMMIT");
    res.json({ workspace_id:invite.rows[0].workspace_id,joined:true,live_share_enabled:false });
  } catch(e) { await client.query("ROLLBACK"); next(e); } finally { client.release(); }
});
app.patch("/v1/workspaces/:workspaceId/consent", auth, requireMember, async (req: AuthedRequest,res,next) => {
  const parsed = z.object({ live_share_enabled:z.boolean(),share_until:z.string().datetime().nullable().optional(),sos_alerts_enabled:z.boolean() }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error:"invalid_consent_settings" });
  try {
    await pool.query("UPDATE workspace_members SET live_share_enabled=$3,share_until=$4,sos_alerts_enabled=$5 WHERE workspace_id=$1 AND user_id=$2",[req.params.workspaceId,req.userId,parsed.data.live_share_enabled,parsed.data.share_until ?? null,parsed.data.sos_alerts_enabled]);
    await pool.query("INSERT INTO workspace_consent_events(workspace_id,user_id,live_share_enabled,share_until,sos_alerts_enabled) VALUES($1,$2,$3,$4,$5)",[req.params.workspaceId,req.userId,parsed.data.live_share_enabled,parsed.data.share_until ?? null,parsed.data.sos_alerts_enabled]);
    res.json({ live_share_enabled:parsed.data.live_share_enabled,share_until:parsed.data.share_until ?? null,sos_alerts_enabled:parsed.data.sos_alerts_enabled });
  } catch(e) { next(e); }
});
app.post("/v1/workspaces/:workspaceId/incidents/:incidentId/confirm", auth, requireMember, async (req: AuthedRequest,res,next) => {
  try {
    const updated = await pool.query(
      "UPDATE safety_incidents SET state='dispatch_requested',escalation_tier=2,updated_at=now() WHERE id=$1 AND workspace_id=$2 AND state IN ('countdown','active_sos') RETURNING id,state",
      [req.params.incidentId,req.params.workspaceId]
    );
    if (!updated.rowCount) return res.status(404).json({ error:"incident_not_found_or_not_confirmable" });
    await pool.query("INSERT INTO dispatch_outbox(workspace_id,incident_id,event_type,payload) VALUES($1,$2,'circle_notify',$3)",[req.params.workspaceId,req.params.incidentId,{event:"user_confirmed_threat",confirmed_by:req.userId}]);
    await pool.query("INSERT INTO dispatch_outbox(workspace_id,incident_id,event_type,payload) VALUES($1,$2,'external_dispatch_webhook',$3)",[req.params.workspaceId,req.params.incidentId,{event:"user_confirmed_threat",confirmed_by:req.userId}]);
    res.json({ incident:updated.rows[0],external_dispatch_queued:true,note:"Dispatch request queued. Actual delivery requires a verified provider endpoint and worker credentials." });
  } catch(e) { next(e); }
});
app.post("/v1/workspaces/:workspaceId/incidents/:incidentId/cancel", auth, requireMember, async (req: AuthedRequest,res,next) => {
  try {
    const updated = await pool.query(
      "UPDATE safety_incidents SET state='cancelled',updated_at=now() WHERE id=$1 AND workspace_id=$2 AND state IN ('countdown','active_sos') RETURNING id,state",
      [req.params.incidentId,req.params.workspaceId]
    );
    if (!updated.rowCount) return res.status(404).json({ error:"incident_not_found_or_not_cancellable" });
    res.json({ incident:updated.rows[0] });
  } catch(e) { next(e); }
});
app.post("/v1/workspaces/:workspaceId/incidents/:incidentId/evidence", auth, requireMember, async (req: AuthedRequest,res,next) => {
  const parsed = z.object({
    media_kind:z.enum(["audio","video"]),
    capture_trigger:z.enum(["distress_voice","unknown_voice","manual_sos","countdown_expired"]),
    storage_uri:z.string().min(8).max(2048).regex(/^(s3|gs):\/\//),
    sha256_hex:z.string().regex(/^[a-fA-F0-9]{64}$/),
    duration_sec:z.number().int().positive().max(86400)
  }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error:"invalid_evidence_metadata" });
  try {
    const incident = await pool.query("SELECT id FROM safety_incidents WHERE id=$1 AND workspace_id=$2",[req.params.incidentId,req.params.workspaceId]);
    if (!incident.rowCount) return res.status(404).json({ error:"incident_not_found" });
    const inserted = await pool.query(
      "INSERT INTO incident_evidence_recordings(incident_id,workspace_id,recorded_by_user,media_kind,capture_trigger,storage_uri,sha256_hex,duration_sec,is_uploading,completed_at) VALUES($1,$2,$3,$4,$5,$6,$7,$8,FALSE,now()) RETURNING id,media_kind,storage_uri,sha256_hex,duration_sec,completed_at",
      [req.params.incidentId,req.params.workspaceId,req.userId,parsed.data.media_kind,parsed.data.capture_trigger,parsed.data.storage_uri,parsed.data.sha256_hex,parsed.data.duration_sec]
    );
    res.status(201).json({ evidence:inserted.rows[0] });
  } catch(e) { next(e); }
});
app.use((err: unknown,_req:Request,res:Response,_next:NextFunction) => {
  const message = err instanceof z.ZodError ? "invalid_request" : "internal_error";
  const status = err instanceof z.ZodError ? 400 : 500;
  if (status === 500) console.error(err);
  res.status(status).json({ error:message });
});
app.listen(port, () => console.log(`CJASOS API listening on ${port}`));
