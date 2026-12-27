-- Disposable, unscored executions. No submission ordinal, replay or public frame.
CREATE TABLE code_run (
    id uuid PRIMARY KEY,
    match_id uuid NOT NULL REFERENCES arena_match,
    guest_id uuid NOT NULL REFERENCES guest,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    expires_at timestamptz NOT NULL DEFAULT clock_timestamp()+interval '60 seconds',
    language text NOT NULL,
    source_enc bytea,
    stdin_enc bytea,
    lease uuid,
    status text NOT NULL DEFAULT 'RUNNING',
    output_enc bytea,
    truncated boolean NOT NULL DEFAULT false
);
CREATE UNIQUE INDEX one_pending_run ON code_run(guest_id) WHERE status='RUNNING';
CREATE INDEX pending_runs ON code_run(created_at) WHERE lease IS NULL AND status='RUNNING';
CREATE INDEX expired_runs ON code_run(expires_at);
