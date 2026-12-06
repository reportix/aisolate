-- The lending record (docs/lending.md): who borrows what from an airlock's lending, and which models its rows reach.
-- Written by comparing, once per transaction just before it commits, what the rows say with what the record last
-- wrote, and appending the difference; append-only, as version_events.
CREATE TABLE lending_events (               -- append-only, as version_events
    id                bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    at                timestamptz NOT NULL DEFAULT now(),
    actor             text NOT NULL,
    event             text NOT NULL CHECK (event IN ('lent','tools_changed','version_moved','withdrawn',
                                                     'borrower_version')),
    space             text NOT NULL,        -- the lending airlock's space
    airlock           text NOT NULL,        -- the lending airlock
    version           text NOT NULL,        -- the lending version when written; version_moved: the new one
    borrower_space    text,                 -- null on version_moved alone
    borrower          text,
    tools             jsonb,                -- lent, tools_changed (after), withdrawn (what was lent)
    tools_before      jsonb,                -- tools_changed
    version_before    text,                 -- version_moved
    borrowing_version text,                 -- borrower_version
    models            jsonb,                -- borrower_version: [{id, provider, model}]
    why               text CHECK (why IN ('removed','version','deleted')),  -- withdrawn alone
    CHECK ((event = 'version_moved') = (borrower IS NULL)),
    CHECK ((event = 'withdrawn') = (why IS NOT NULL)),
    CHECK ((event = 'borrower_version') = (borrowing_version IS NOT NULL))
);

CREATE INDEX lending_events_airlock ON lending_events (space, airlock, id);

CREATE FUNCTION lending_events_refuse() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'lending_events is append-only: % refused', TG_OP USING ERRCODE = 'insufficient_privilege';
END $$;
CREATE TRIGGER lending_events_append_only BEFORE UPDATE OR DELETE ON lending_events
    FOR EACH ROW EXECUTE FUNCTION lending_events_refuse();
CREATE TRIGGER lending_events_no_truncate BEFORE TRUNCATE ON lending_events
    FOR EACH STATEMENT EXECUTE FUNCTION lending_events_refuse();
GRANT SELECT, INSERT ON lending_events TO aisolate_audit_writer;

-- The newest row of an airlock's record each developer of its space was shown: mutable, unlike the record. The
-- backend's own role creates it here and owns it, so it reads and upserts it with no grant, as person_keys.
CREATE TABLE lending_seen (
    space   text,
    airlock text,
    email   text,
    seen    bigint NOT NULL,
    PRIMARY KEY (space, airlock, email)
);
