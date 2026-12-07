-- The reconciliation's scans of each entry's rows, newest first (LendingEvents.lastOfEachEntry, modelsSinceLent).
-- event follows the order the scans read in: each scan keeps some events alone, which the index then tells apart
-- without reading the table. Without it the planner kept lastOfEachEntry on lending_events_airlock, the smaller index.
CREATE INDEX lending_events_entry ON lending_events (space, airlock, borrower_space, borrower, id DESC, event);
