-- The reconciliation's reads of each lending entry's rows (LendingEvents.modelsSinceLent, lastOfEachEntry).
-- event comes before id: for each borrower_version row, modelsSinceLent asks for its entry's last lent row, which is
-- then one lookup in the index rather than a walk down the entry's rows, newest first, until a lent one.
CREATE INDEX lending_events_entry ON lending_events (space, airlock, borrower_space, borrower, event, id DESC);
