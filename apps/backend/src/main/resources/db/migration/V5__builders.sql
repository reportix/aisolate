-- Builders: what a version built in the AIsolate UI records, and the record of every step.
ALTER TABLE airlock_versions
    ADD COLUMN opened           boolean NOT NULL DEFAULT false,   -- a developer opened it for building
    ADD COLUMN built_from       text,                             -- the opened version it follows
    ADD COLUMN built_by         text,                             -- its builder's e-mail, lower-cased
    ADD COLUMN state            text CHECK (state IN ('draft','awaiting_approval','published','stopped','withdrawn')),
    ADD COLUMN testers          jsonb,                            -- lower-cased e-mails; null once published
    ADD COLUMN invalid_reason   text,                             -- why it no longer fits the opened version's code
    ADD COLUMN publication_note text,
    ADD COLUMN review_note      text,
    ADD COLUMN running_since    timestamptz,                      -- built, restarted or refused: where idle days count from
    ADD CONSTRAINT built_version_whole CHECK (
        (built_from IS NULL) = (built_by IS NULL) AND (built_from IS NULL) = (state IS NULL)),
    ADD CONSTRAINT built_version_is_not_opened CHECK (NOT (opened AND built_from IS NOT NULL)),
    ADD CONSTRAINT built_version_has_no_code CHECK (built_from IS NULL OR jar_digest IS NULL),
    ADD CONSTRAINT built_from_is_a_version FOREIGN KEY (airlock_id, built_from)
        REFERENCES airlock_versions (airlock_id, version);

CREATE INDEX airlock_versions_built_from ON airlock_versions (airlock_id, built_from)
    WHERE built_from IS NOT NULL;

CREATE TABLE version_events (               -- append-only, as credential_events
    id        bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    at        timestamptz NOT NULL DEFAULT now(),
    actor     text NOT NULL,
    action    text NOT NULL CHECK (action IN ('opened','closed','built','publication_asked','approved','refused',
                                              'withdrawn','stopped','restarted','invalid','repaired')),
    space     text NOT NULL,
    airlock   text NOT NULL,
    version   text NOT NULL,
    built_by  text,                         -- the version's builder; null on opened and closed
    note      text
);

CREATE INDEX version_events_version ON version_events (space, airlock, version, id);

CREATE FUNCTION version_events_refuse() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'version_events is append-only: % refused', TG_OP USING ERRCODE = 'insufficient_privilege';
END $$;
CREATE TRIGGER version_events_append_only BEFORE UPDATE OR DELETE ON version_events
    FOR EACH ROW EXECUTE FUNCTION version_events_refuse();
CREATE TRIGGER version_events_no_truncate BEFORE TRUNCATE ON version_events
    FOR EACH STATEMENT EXECUTE FUNCTION version_events_refuse();
GRANT SELECT, INSERT ON version_events TO aisolate_audit_writer;
