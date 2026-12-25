ALTER TABLE submission ADD COLUMN replay_seq integer;

CREATE TABLE replay_chunk (
    id uuid PRIMARY KEY,
    match_id uuid NOT NULL,
    seat_no smallint NOT NULL,
    first_seq integer NOT NULL CHECK(first_seq > 0),
    last_seq integer NOT NULL CHECK(last_seq BETWEEN first_seq AND 12000),
    last_ms integer NOT NULL,
    model_length integer NOT NULL,
    raw_bytes integer NOT NULL,
    payload bytea NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (match_id, seat_no) REFERENCES seat,
    UNIQUE (match_id, seat_no, first_seq)
);
CREATE INDEX replay_expiry ON replay_chunk(created_at);
CREATE INDEX diagnostic_expiry ON submission(finished_at) WHERE diagnostic IS NOT NULL;
