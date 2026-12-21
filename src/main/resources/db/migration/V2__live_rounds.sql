CREATE TABLE problem_revision (
    id text PRIMARY KEY,
    title text NOT NULL,
    statement text NOT NULL,
    constraints_text text NOT NULL,
    sample_input text NOT NULL,
    sample_output text NOT NULL,
    generator_ref text NOT NULL
);
INSERT INTO problem_revision VALUES
('peak-v1','Peak Window',
 'Find the largest sum of any contiguous block of exactly k integers. A block may contain negative numbers.',
 '1 ≤ k ≤ n ≤ 100000 | −1000000000 ≤ a[i] ≤ 1000000000',
 E'2\n6 3\n4 -2 7 1 3 -5\n4 2\n-8 -3 -1 -7', E'11\n-4', 'WINDOW'),
('pairs-v1','Pair Radar',
 'Count the pairs of distinct indices i < j whose values add up to k. Equal values at different positions count separately.',
 '1 ≤ n ≤ 100000 | −1000000000 ≤ k, a[i] ≤ 1000000000',
 E'2\n5 6\n1 5 3 3 5\n4 0\n0 0 0 0', E'3\n6', 'PAIRS');

ALTER TABLE arena_match
    DROP CONSTRAINT arena_match_phase_check,
    DROP CONSTRAINT arena_match_check,
    ADD COLUMN problem_id text REFERENCES problem_revision,
    ADD COLUMN manifest_digest bytea,
    ADD COLUMN revision bigint NOT NULL DEFAULT 0,
    ADD COLUMN starts_at timestamptz,
    ADD COLUMN deadline timestamptz,
    ADD COLUMN wake_at timestamptz,
    ADD COLUMN next_ordinal bigint NOT NULL DEFAULT 1,
    ADD COLUMN winner smallint,
    ADD COLUMN reason text,
    ADD CONSTRAINT match_phase CHECK (phase IN ('PREPARING','READY','LIVE','SETTLING','FINISHED','VOID')),
    ADD CONSTRAINT match_terminal CHECK ((phase IN ('FINISHED','VOID')) = (ended_at IS NOT NULL)),
    ADD CONSTRAINT winner_is_participant FOREIGN KEY (id,winner) REFERENCES seat(match_id,seat_no),
    ADD CONSTRAINT valid_winner CHECK (winner IS NULL OR phase='FINISHED'),
    ADD CONSTRAINT valid_clock CHECK (deadline > starts_at);
CREATE INDEX arena_due ON arena_match(wake_at) WHERE wake_at IS NOT NULL;
ALTER TABLE seat ADD COLUMN ready boolean NOT NULL DEFAULT false;

-- No source text or test payloads in preview submissions.
CREATE TABLE mock_submission (
    match_id uuid NOT NULL,
    ordinal bigint NOT NULL,
    seat_no smallint NOT NULL,
    request_id uuid NOT NULL,
    language text NOT NULL,
    scenario text NOT NULL,
    target_passes int NOT NULL CHECK (target_passes BETWEEN 0 AND 10),
    received_at timestamptz NOT NULL,
    passed int NOT NULL DEFAULT 0 CHECK (passed BETWEEN 0 AND 10),
    status text NOT NULL CHECK (status IN ('RUNNING','AC','WA','TLE','CE','CANCELED')),
    PRIMARY KEY (match_id,ordinal),
    FOREIGN KEY (match_id,seat_no) REFERENCES seat(match_id,seat_no),
    UNIQUE (match_id,seat_no,request_id)
);
CREATE UNIQUE INDEX one_running ON mock_submission(match_id,seat_no) WHERE status='RUNNING';
