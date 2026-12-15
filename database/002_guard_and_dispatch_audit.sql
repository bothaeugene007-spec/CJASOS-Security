CREATE TABLE IF NOT EXISTS workspace_guard_events (
  id BIGSERIAL PRIMARY KEY,
  workspace_id UUID NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
  user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  armed BOOLEAN NOT NULL,
  auto_record_mode TEXT NOT NULL CHECK (auto_record_mode IN ('audio_only','audio_and_video')),
  changed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_guard_events_ws_user
  ON workspace_guard_events(workspace_id,user_id,changed_at DESC);

CREATE INDEX IF NOT EXISTS idx_dispatch_outbox_due
  ON dispatch_outbox(next_attempt_at,created_at)
  WHERE status IN ('pending','failed');
