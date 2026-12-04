-- A person's conversations with an airlock: the earlier questions an airlock's memory handlers are handed. Text is
-- sealed with the person's memory key (person_keys, purpose memory); who has conversations where, their ids, times
-- and counts stay readable. Not append-only: retention, the person and an admin remove rows.
CREATE TABLE conversations (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    space            text NOT NULL,
    airlock          text NOT NULL,
    subject          text NOT NULL CHECK (subject <> '' AND octet_length(subject) <= 1024),
    conversation_id  text NOT NULL CHECK (conversation_id ~ '^([A-Za-z0-9_-]{8,64}|default)$'),
    -- no reference: a memory key that no longer opens is replaced, and its conversations age out
    key_id           text NOT NULL,
    created_at       timestamptz NOT NULL DEFAULT now(),
    last_exchange_at timestamptz NOT NULL DEFAULT now(),
    next_position    bigint NOT NULL DEFAULT 1 CHECK (next_position >= 1),
    UNIQUE (space, airlock, subject, conversation_id)
);
CREATE INDEX conversations_idle ON conversations (space, airlock, last_exchange_at);

CREATE TABLE conversation_exchanges (
    conversation bigint NOT NULL REFERENCES conversations (id) ON DELETE CASCADE,
    position     bigint NOT NULL CHECK (position >= 1),
    at           timestamptz NOT NULL,
    version      text NOT NULL,
    -- the audit line's trace id or none: kept in clear, free text here would be an exchange's one readable part
    trace_id     text CHECK (trace_id ~ '^[0-9a-f]{32}$'),
    ticket       text NOT NULL UNIQUE,                 -- the id of the ticket that wrote it
    question     bytea NOT NULL CHECK (octet_length(question) > 28),   -- nonce, ciphertext, tag
    answer       bytea,                                -- sealed alike; NULL until history is built, and when not kept
    PRIMARY KEY (conversation, position)
);

-- An admin's erasures: who, when, whose, where and how many, never text. Append-only, as credential_events.
CREATE TABLE conversation_events (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    at            timestamptz NOT NULL DEFAULT now(),
    actor         text NOT NULL,
    action        text NOT NULL CHECK (action IN ('erased')),
    subject       text NOT NULL,
    space         text,                                -- NULL: every space
    airlock       text,                                -- NULL: every airlock
    conversations int NOT NULL,
    exchanges     int NOT NULL
);

CREATE FUNCTION conversation_events_refuse() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'conversation_events is append-only: % refused', TG_OP USING ERRCODE = 'insufficient_privilege';
END $$;
CREATE TRIGGER conversation_events_append_only BEFORE UPDATE OR DELETE ON conversation_events
    FOR EACH ROW EXECUTE FUNCTION conversation_events_refuse();
CREATE TRIGGER conversation_events_no_truncate BEFORE TRUNCATE ON conversation_events
    FOR EACH STATEMENT EXECUTE FUNCTION conversation_events_refuse();

GRANT SELECT, INSERT ON conversation_events TO aisolate_audit_writer;
