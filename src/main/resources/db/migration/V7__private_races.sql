-- A reusable group owns many independent matches. Link secrets never enter the database.
CREATE TABLE race_room (
    id uuid PRIMARY KEY,
    host uuid REFERENCES guest,
    capacity smallint NOT NULL CHECK (capacity BETWEEN 2 AND 8),
    difficulty text NOT NULL CHECK (difficulty IN ('ANY','EASY','MEDIUM','HARD')),
    round_no integer NOT NULL DEFAULT 0,
    closed_at timestamptz
);
CREATE TABLE race_member (
    room_id uuid NOT NULL REFERENCES race_room,
    guest_id uuid PRIMARY KEY REFERENCES guest,
    slot smallint NOT NULL CHECK (slot BETWEEN 1 AND 8),
    ready boolean NOT NULL DEFAULT false,
    joined_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    seen_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (room_id,slot)
);
CREATE INDEX race_presence ON race_member(seen_at);
CREATE TABLE race_invite (
    room_id uuid PRIMARY KEY REFERENCES race_room,
    digest bytea NOT NULL UNIQUE CHECK (octet_length(digest)=32),
    expires_at timestamptz NOT NULL
);
ALTER TABLE arena_match
    ADD COLUMN race_id uuid REFERENCES race_room,
    ADD COLUMN round_no integer,
    DROP CONSTRAINT valid_winner,
    ADD CONSTRAINT valid_winner CHECK (winner IS NULL OR phase='FINISHED'
        OR (race_id IS NOT NULL AND phase IN ('LIVE','SETTLING'))),
    ADD CONSTRAINT private_race CHECK (
        (race_id IS NULL AND round_no IS NULL) OR
        (race_id IS NOT NULL AND mode='PRIVATE' AND round_no IS NOT NULL AND round_no>0)
    ),
    ADD UNIQUE(race_id,round_no);
CREATE UNIQUE INDEX one_active_race ON arena_match(race_id) WHERE race_id IS NOT NULL AND ended_at IS NULL;
ALTER TABLE seat DROP CONSTRAINT seat_seat_no_check,
    ADD CHECK (seat_no BETWEEN 1 AND 8),
    ADD COLUMN withdrawn boolean NOT NULL DEFAULT false;

-- Enforce the mode-specific upper bound even if a new writer bypasses the lobby.
CREATE FUNCTION check_seat_capacity() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.seat_no > (SELECT coalesce(r.capacity,2) FROM arena_match m
        LEFT JOIN race_room r ON r.id=m.race_id WHERE m.id=NEW.match_id) THEN
        RAISE EXCEPTION 'Seat exceeds room capacity' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER enforce_seat_capacity BEFORE INSERT OR UPDATE OF match_id, seat_no ON seat
    FOR EACH ROW EXECUTE FUNCTION check_seat_capacity();
