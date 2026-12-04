-- A gateway's two audit lines (docs/audit.md): gateway_request, recorded before the model is called and so without
-- an outcome, and gateway_answer, with an outcome of its own. V1 left the event and outcome checks unnamed: PostgreSQL
-- named them audit_events_event_check and audit_events_outcome_check, on the table and on each partition alike, which
-- the drop reaches through the table. V9 replaced the event check for a door's tool_call line: this one keeps its
-- events and adds the gateway's. The model id column, added to the table, reaches each partition the same way.
ALTER TABLE audit_events
    -- the gateway's model id on a gateway line (its model.id), null on any other event: the Audit list names it
    ADD COLUMN model_id text,
    DROP CONSTRAINT audit_events_event_check,
    DROP CONSTRAINT audit_events_outcome_check,
    ALTER COLUMN outcome DROP NOT NULL,
    ADD CONSTRAINT audit_events_event_check
        CHECK (event IN ('exchange', 'refusal', 'tool_call', 'gateway_request', 'gateway_answer')),
    -- a request line alone has no outcome
    ADD CONSTRAINT audit_events_outcome_by_event CHECK ((event = 'gateway_request') = (outcome IS NULL)),
    ADD CONSTRAINT audit_events_outcome_check
        CHECK (outcome IS NULL OR outcome IN ('answered', 'dont_know', 'refused', 'error',
                                              'upstream_error', 'cut', 'aborted', 'timeout'));
