-- An airlock pod seals the text of an audit line for the person who asked (docs/audit.md): the table keeps the
-- readable columns and the body as stored, so no column holds a question or an answer. The lines stored before
-- sealing stay, marked clear, with the body their chain was computed over.
ALTER TABLE audit_events
    DROP COLUMN question,
    DROP COLUMN answer,
    ADD COLUMN key_id text CHECK (key_id ~ '^pk_[0-9a-f]{16}$'),
    ADD COLUMN text_mode text NOT NULL DEFAULT 'clear' CHECK (text_mode IN ('sealed', 'clear')),
    ADD CHECK ((text_mode = 'sealed') = (key_id IS NOT NULL));
-- every line stored from now on names its mode
ALTER TABLE audit_events ALTER COLUMN text_mode DROP DEFAULT;
