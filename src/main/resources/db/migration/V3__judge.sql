-- Keep M2 simulation history separate. Only real submissions can settle a new round.
CREATE TABLE submission (
    id uuid PRIMARY KEY,
    match_id uuid NOT NULL,
    seat_no smallint NOT NULL,
    ordinal bigint NOT NULL,
    request_id uuid NOT NULL,
    language text NOT NULL CHECK(language IN ('c','cpp20','java21','python3','pypy3')),
    digest bytea NOT NULL,
    source_enc bytea,
    received_at timestamptz NOT NULL,
    status text NOT NULL CHECK(status IN ('RUNNING','AC','WA','TLE','MLE','OLE','CE','RE','CANCELED','ERROR')),
    passed integer NOT NULL DEFAULT 0 CHECK (passed BETWEEN 0 AND 10),
    diagnostic text,
    cpu_us bigint,
    peak_bytes bigint,
    images text,
    attempt integer NOT NULL DEFAULT 0,
    lease uuid,
    lease_until timestamptz,
    finished_at timestamptz,
    UNIQUE (match_id, ordinal),
    UNIQUE (match_id,seat_no,request_id),
    FOREIGN KEY (match_id,seat_no) REFERENCES seat,
    CHECK ((status='RUNNING') = (source_enc IS NOT NULL))
);
CREATE UNIQUE INDEX one_active_submission ON submission(match_id,seat_no) WHERE status='RUNNING';
CREATE INDEX submission_history ON submission(match_id,seat_no,ordinal DESC);

-- Keep the durable intent until a verdict commits. Re-publication also repairs a lost Redis stream.
CREATE TABLE judge_outbox (
    job_id uuid PRIMARY KEY REFERENCES submission ON DELETE CASCADE,
    due_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX pending_judge ON judge_outbox(due_at);
