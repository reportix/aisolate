-- The connectors a borrowing version reaches, on its borrower_version rows (docs/lending.md, The lending record).
ALTER TABLE lending_events ADD COLUMN connectors jsonb;                         -- [{space, airlock}]
ALTER TABLE lending_events ADD CONSTRAINT lending_events_connectors_only_on_borrower_version
    CHECK (connectors IS NULL OR event = 'borrower_version');
