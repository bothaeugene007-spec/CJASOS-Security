import "dotenv/config";
import { createHmac } from "node:crypto";
import { Pool } from "pg";

const pool = new Pool({ connectionString: process.env.DATABASE_URL, ssl: process.env.DATABASE_SSL === "true" ? { rejectUnauthorized: process.env.DATABASE_SSL_REJECT_UNAUTHORIZED !== "false" } : undefined });
const pollMs = Number(process.env.DISPATCH_POLL_MS || 3000);
const maxAttempts = Number(process.env.DISPATCH_MAX_ATTEMPTS || 8);

type OutboxRow = { id:string; workspace_id:string; incident_id:string; event_type:string; payload:Record<string,unknown>; attempts:number };

async function deliverWebhook(row: OutboxRow): Promise<void> {
  const providers = await pool.query(
    "SELECT provider_name,webhook_url,signing_secret_ref FROM dispatch_provider_config WHERE workspace_id=$1 AND enabled=TRUE",
    [row.workspace_id]
  );
  if (!providers.rowCount) throw new Error("No enabled, verified security provider is configured for this workspace.");
  const incident = await pool.query(
    "SELECT id,trigger_type,state,escalation_tier,opened_at,ST_Y(latest_location::geometry) AS latitude,ST_X(latest_location::geometry) AS longitude FROM safety_incidents WHERE id=$1",
    [row.incident_id]
  );
  const evidence = await pool.query(
    "SELECT media_kind,storage_uri,sha256_hex,duration_sec FROM incident_evidence_recordings WHERE incident_id=$1 AND completed_at IS NOT NULL ORDER BY created_at DESC",
    [row.incident_id]
  );
  for (const provider of providers.rows) {
    const target = new URL(provider.webhook_url);
    if (target.protocol !== "https:" || target.username || target.password || target.hostname === "localhost" || target.hostname.endsWith(".local")) {
      throw new Error("Security provider webhook must use a public HTTPS URL without embedded credentials.");
    }
    // Secret references are environment variable names, never secret values stored in the DB.
    const secret = process.env[provider.signing_secret_ref];
    if (!secret || secret.length < 32) throw new Error(`Missing or weak webhook signing secret: ${provider.signing_secret_ref}`);
    const body = JSON.stringify({
      event_id: row.id,
      event_type: "cjasos.incident.dispatch_requested",
      workspace_id: row.workspace_id,
      incident: incident.rows[0],
      trigger: row.payload,
      evidence: evidence.rows
    });
    const timestamp = Math.floor(Date.now()/1000).toString();
    const signature = createHmac("sha256",secret).update(`${timestamp}.${body}`).digest("hex");
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 10000);
    try {
      const response = await fetch(provider.webhook_url,{
        method:"POST",
        headers:{"content-type":"application/json","x-cjasos-event-id":row.id,"x-cjasos-timestamp":timestamp,"x-cjasos-signature":`sha256=${signature}`},
        body,
        signal:controller.signal
      });
      if (!response.ok) throw new Error(`Provider ${provider.provider_name} returned HTTP ${response.status}`);
      await pool.query(
        "INSERT INTO alert_delivery_attempts(outbox_id,incident_id,channel,destination,provider_msg_id,status) VALUES($1,$2,'webhook',$3,$4,'sent')",
        [row.id,row.incident_id,provider.webhook_url,response.headers.get("x-request-id")]
      );
    } finally { clearTimeout(timeout); }
  }
}

async function processOne(): Promise<boolean> {
  const client = await pool.connect();
  let row: OutboxRow | undefined;
  try {
    await client.query("BEGIN");
    const selected = await client.query(
      "SELECT id,workspace_id,incident_id,event_type,payload,attempts FROM dispatch_outbox WHERE status IN ('pending','failed') AND attempts < $1 AND next_attempt_at<=now() ORDER BY created_at FOR UPDATE SKIP LOCKED LIMIT 1"
      , [maxAttempts]
    );
    if (!selected.rowCount) { await client.query("COMMIT"); return false; }
    const selectedRow = selected.rows[0] as OutboxRow;
    row = selectedRow;
    await client.query("UPDATE dispatch_outbox SET status='processing',attempts=attempts+1 WHERE id=$1",[selectedRow.id]);
    await client.query("COMMIT");
  } catch (error) { await client.query("ROLLBACK"); throw error; }
  finally { client.release(); }

  if (!row) return false;
  const claimed = row;
  try {
    if (claimed.event_type === "external_dispatch_webhook") {
      await deliverWebhook(claimed);
    } else {
      // Circle alerts are sent through FCM when service credentials are configured.
      const serviceAccountRaw = process.env.FIREBASE_SERVICE_ACCOUNT_JSON;
      if (!serviceAccountRaw) throw new Error("FCM is not configured: set FIREBASE_SERVICE_ACCOUNT_JSON before enabling push delivery.");
      const imported = await import("firebase-admin");
      const admin = imported.default;
      if (!admin.apps.length) {
        const credentials = JSON.parse(serviceAccountRaw);
        admin.initializeApp({credential:admin.credential.cert(credentials)});
      }
      const members = await pool.query(
        "SELECT DISTINCT t.token FROM workspace_members m JOIN user_device_tokens t ON t.user_id=m.user_id AND t.is_active=TRUE WHERE m.workspace_id=$1 AND m.sos_alerts_enabled=TRUE",
        [claimed.workspace_id]
      );
      const incident = await pool.query("SELECT id,trigger_type,state FROM safety_incidents WHERE id=$1",[claimed.incident_id]);
      const tokens = members.rows.map((r:any)=>r.token as string);
      if (!tokens.length) {
        throw new Error("No active, opted-in device tokens exist for this workspace; SOS alert was not delivered.");
      }
      {
        const result = await admin.messaging().sendEachForMulticast({
          tokens,
          notification:{title:"CJASOS safety alert",body:`Safety incident: ${incident.rows[0]?.trigger_type || "SOS"}`},
          data:{incident_id:claimed.incident_id,workspace_id:claimed.workspace_id,state:incident.rows[0]?.state || "unknown"}
        });
        for (let i=0;i<result.responses.length;i++) {
          const response=result.responses[i];
          await pool.query(
            "INSERT INTO alert_delivery_attempts(outbox_id,incident_id,channel,destination,status,error_message,provider_msg_id) VALUES($1,$2,'fcm',$3,$4,$5,$6)",
            [claimed.id,claimed.incident_id,tokens[i],response.success?"sent":"failed",response.success?null:response.error?.message || "FCM error",response.success?response.messageId:null]
          );
          if (!response.success && ["messaging/registration-token-not-registered","messaging/invalid-registration-token"].includes(response.error?.code || "")) {
            await pool.query("UPDATE user_device_tokens SET is_active=FALSE WHERE token=$1",[tokens[i]]);
          }
        }
        if (result.failureCount) throw new Error(`FCM delivery failed for ${result.failureCount} device(s)`);
      }
    }
    await pool.query("UPDATE dispatch_outbox SET status='sent',sent_at=now() WHERE id=$1",[claimed.id]);
  } catch (error) {
    const message = error instanceof Error ? error.message : "Unknown dispatch error";
    const nextAttempt = Math.min(3600,Math.pow(2,Math.min(claimed.attempts+1,10))*5);
    await pool.query(
      "UPDATE dispatch_outbox SET status=$2,next_attempt_at=now()+make_interval(secs=>$3::int) WHERE id=$1",
      [claimed.id,claimed.attempts+1>=maxAttempts?"failed":"pending",nextAttempt]
    );
    console.error("CJASOS dispatch attempt failed",claimed.id,message);
  }
  return true;
}

async function run() {
  console.log("CJASOS dispatch worker started");
  while (true) {
    try { const processed=await processOne(); if (!processed) await new Promise(r=>setTimeout(r,pollMs)); }
    catch (error) { console.error("Dispatch worker loop error",error); await new Promise(r=>setTimeout(r,pollMs)); }
  }
}
run().catch(error=>{console.error(error);process.exit(1);});
