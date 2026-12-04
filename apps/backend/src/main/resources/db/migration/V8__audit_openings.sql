-- Openings (docs/audit.md): an auditor asks to read the text of one person's sealed audit lines over a period, an
-- approver agrees, the requester reads. audit_openings holds each request as it stands; audit_opening_events is the
-- record of every step, which the reset leaves as it is: the person keys it names outlive the spaces.
CREATE TABLE audit_openings (
    id               bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    key_id           text        NOT NULL CHECK (key_id ~ '^pk_[0-9a-f]{16}$'),
    person_user      text,                                  -- the user of the newest line under the key
    person_client    text,                                  -- and its client
    period_from      date        NOT NULL,
    period_to        date        NOT NULL,                  -- inclusive
    space            text,
    airlock          text,
    reason           text        NOT NULL CHECK (reason <> ''),
    requester_sub    text        NOT NULL,
    requester        text        NOT NULL,                  -- Creator.actor
    requester_role   text        NOT NULL CHECK (requester_role IN ('auditor', 'developer')),
    state            text        NOT NULL CHECK (state IN ('requested','approved','denied','withdrawn','lapsed','closed','expired')),
    requested_at     timestamptz NOT NULL,
    decided_by_sub   text,
    decided_by       text,
    decided_at       timestamptz,
    note             text,
    expires_at       timestamptz,
    ended_at         timestamptz,
    CHECK (period_to >= period_from),
    CHECK (airlock IS NULL OR space IS NOT NULL),
    CHECK ((expires_at IS NOT NULL) = (state IN ('approved', 'closed', 'expired')))
);
CREATE INDEX audit_openings_state ON audit_openings (state, id);
CREATE INDEX audit_openings_requester ON audit_openings (requester_sub, id);

-- The record: append-only as audit_events, one chain for the install, months dropped with the trail's. body is the
-- canonical JSON the hash covers, hash = sha256(prev_hash || body) from 64 zeros; the columns are read from it, and
-- verify checks they still agree with it.
CREATE TABLE audit_opening_events (
    id         bigint      GENERATED ALWAYS AS IDENTITY,
    at         timestamptz NOT NULL,
    opening_id bigint      NOT NULL,
    event      text        NOT NULL CHECK (event IN ('requested','approved','denied','withdrawn','lapsed','closed',
                                                     'expired','key_unwrapped','read','unreadable')),
    actor      text,
    body       text        NOT NULL,
    prev_hash  text        NOT NULL,
    hash       text        NOT NULL,
    PRIMARY KEY (id, at)
) PARTITION BY RANGE (at);
CREATE INDEX audit_opening_events_opening ON audit_opening_events (opening_id, id);

-- As V1 writes them for audit_events, which name their table: Flyway keeps V1 as it was applied.
CREATE FUNCTION audit_opening_events_refuse() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'audit_opening_events is append-only: % refused', TG_OP USING ERRCODE = 'insufficient_privilege';
END $$;
CREATE TRIGGER audit_opening_events_append_only BEFORE UPDATE OR DELETE ON audit_opening_events
    FOR EACH ROW EXECUTE FUNCTION audit_opening_events_refuse();
CREATE TRIGGER audit_opening_events_no_truncate BEFORE TRUNCATE ON audit_opening_events
    FOR EACH STATEMENT EXECUTE FUNCTION audit_opening_events_refuse();

-- The month holding `day`, in UTC, as its own partition audit_opening_events_YYYY_MM; nothing when it exists.
CREATE FUNCTION audit_opening_events_partition(day date) RETURNS void LANGUAGE plpgsql AS $$
DECLARE
    first date := date_trunc('month', day)::date;
    part text := 'audit_opening_events_' || to_char(first, 'YYYY_MM');
BEGIN
    EXECUTE format('CREATE TABLE IF NOT EXISTS %I PARTITION OF audit_opening_events FOR VALUES FROM (%L) TO (%L)',
        part, first::timestamp AT TIME ZONE 'UTC', (first + interval '1 month')::timestamp AT TIME ZONE 'UTC');
    -- The row triggers reach a partition from its parent; TRUNCATE of the partition itself does not.
    EXECUTE format('CREATE OR REPLACE TRIGGER audit_opening_events_no_truncate BEFORE TRUNCATE ON %I'
        ' FOR EACH STATEMENT EXECUTE FUNCTION audit_opening_events_refuse()', part);
END $$;

-- Retention: drops every month before the one holding `keep_from`; returns how many.
CREATE FUNCTION audit_opening_events_drop_before(keep_from date) RETURNS int LANGUAGE plpgsql AS $$
DECLARE
    part text;
    dropped int := 0;
BEGIN
    FOR part IN
        SELECT c.relname FROM pg_inherits i JOIN pg_class c ON c.oid = i.inhrelid
        WHERE i.inhparent = 'audit_opening_events'::regclass
          AND c.relname < 'audit_opening_events_' || to_char(date_trunc('month', keep_from), 'YYYY_MM')
    LOOP
        EXECUTE format('DROP TABLE %I', part);
        dropped := dropped + 1;
    END LOOP;
    RETURN dropped;
END $$;

SELECT audit_opening_events_partition((now() AT TIME ZONE 'UTC')::date);
SELECT audit_opening_events_partition((now() AT TIME ZONE 'UTC' + interval '1 month')::date);

-- The writer adds to the record and reads it; a request's row is the backend's own, which the writer never touches.
GRANT SELECT, INSERT ON audit_opening_events TO aisolate_audit_writer;

-- A reader lists one person's lines.
CREATE INDEX audit_events_key ON audit_events (key_id, id);
