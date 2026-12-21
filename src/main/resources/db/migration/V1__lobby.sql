CREATE TABLE guest (
    id uuid PRIMARY KEY,
    handle varchar(24) NOT NULL CHECK (handle ~ '^[a-zA-Z0-9_]{2,24}$'),
    token_digest bytea UNIQUE NOT NULL CHECK (octet_length(token_digest) = 32),
    expires_at timestamptz NOT NULL
);
CREATE INDEX guest_expiry ON guest(expires_at);

-- PREPARING is the handoff to the arena. Problem selection belongs to M2.
CREATE TABLE arena_match (
    id uuid PRIMARY KEY,
    mode text NOT NULL CHECK (mode IN ('RANDOM','PRIVATE')),
    phase text NOT NULL CHECK (phase IN ('PREPARING','VOID')),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    ended_at timestamptz,
    CHECK ((phase = 'VOID') = (ended_at IS NOT NULL))
);
CREATE INDEX preparing_expiry ON arena_match(created_at) WHERE phase = 'PREPARING';

CREATE TABLE seat (
    match_id uuid REFERENCES arena_match,
    seat_no smallint CHECK (seat_no IN (1,2)),
    guest_id uuid NOT NULL REFERENCES guest,
    released_at timestamptz,
    PRIMARY KEY (match_id, seat_no),
    UNIQUE (match_id, guest_id)
);
CREATE UNIQUE INDEX one_active_match ON seat(guest_id) WHERE released_at IS NULL;
CREATE INDEX guest_history ON seat(guest_id, released_at DESC);

CREATE TABLE invite (
    id uuid PRIMARY KEY,
    token_digest bytea UNIQUE NOT NULL CHECK (octet_length(token_digest) = 32),
    host uuid NOT NULL REFERENCES guest,
    expires_at timestamptz NOT NULL,
    ready_until timestamptz NOT NULL,
    closed_at timestamptz,
    redeemed_match uuid UNIQUE REFERENCES arena_match,
    CHECK (redeemed_match IS NULL OR closed_at IS NOT NULL)
);
CREATE UNIQUE INDEX one_open_invite ON invite(host) WHERE closed_at IS NULL;
CREATE INDEX invite_expiry ON invite(expires_at);
