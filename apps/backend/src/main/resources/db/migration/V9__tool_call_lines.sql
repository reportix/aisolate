-- A client's call at an airlock's door leaves a tool_call line (docs/audit.md), stored and chained as any line.
-- The baseline declared the event check inline, so PostgreSQL named it audit_events_event_check; each month holds an
-- inherited copy, which dropping and adding the parent's replaces, and the months made later copy the parent's.
ALTER TABLE audit_events
    DROP CONSTRAINT audit_events_event_check,
    ADD CONSTRAINT audit_events_event_check CHECK (event IN ('exchange', 'refusal', 'tool_call'));
