ALTER TABLE race_room ADD COLUMN practice boolean NOT NULL DEFAULT false;
ALTER TABLE race_member ADD COLUMN member_id uuid NOT NULL DEFAULT gen_random_uuid() UNIQUE,
    ADD COLUMN shared boolean NOT NULL DEFAULT false,
    ADD COLUMN requested boolean NOT NULL DEFAULT false,
    ADD COLUMN voted boolean NOT NULL DEFAULT false,
    ADD COLUMN silenced boolean NOT NULL DEFAULT false;

-- The lifetime is fixed even when active players renew their guest cookies.
CREATE TABLE practice (
    room_id uuid PRIMARY KEY REFERENCES race_room,
    id uuid NOT NULL UNIQUE,
    problem_id text NOT NULL REFERENCES problem_revision,
    expires_at timestamptz NOT NULL DEFAULT clock_timestamp()+interval '2 hours',
    writer uuid NOT NULL,
    lease_until timestamptz NOT NULL DEFAULT clock_timestamp()+interval '15 seconds',
    generation bigint NOT NULL DEFAULT 1,
    revision bigint NOT NULL DEFAULT 1,
    language text NOT NULL DEFAULT 'cpp20'
);
CREATE TABLE practice_edit (
    session_id uuid REFERENCES practice(id) ON DELETE CASCADE,
    language text NOT NULL,
    revision bigint NOT NULL,
    source_enc bytea NOT NULL,
    PRIMARY KEY(session_id,language,revision)
);
-- One team job per question, separate from competitive submissions and private runs.
CREATE TABLE practice_job (
    session_id uuid PRIMARY KEY REFERENCES practice(id) ON DELETE CASCADE,
    id uuid NOT NULL UNIQUE,
    revision bigint NOT NULL,
    language text NOT NULL,
    source_enc bytea,
    hidden boolean NOT NULL,
    lease uuid,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    status text NOT NULL DEFAULT 'RUNNING',
    passed integer NOT NULL DEFAULT 0,
    output_enc bytea
);
