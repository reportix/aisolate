import type { Opening } from "../openings";

/**
 * The auditor asks to read Elena's lines of October, in every space, sealed with the key
 * sealedDetail names; shaped as docs/api.md's openings endpoints answer. Seen by an approver: it
 * awaits a decision and is not theirs.
 */
export const requested: Opening = {
  id: 12,
  key_id: "pk_00000000000000a1",
  subject: "5b7e2c1a-9d3f-4e8b-a6c0-1f2d3e4a5b6c",
  user: "elena@example.com",
  client: "acme-chat",
  from: "2026-10-01",
  to: "2026-10-31",
  space: null,
  airlock: null,
  reason: "The October inquiry into the salary answers.",
  requester: "auditor@example.com",
  requester_role: "auditor",
  state: "requested",
  requested_at: "2026-11-02T09:00:00.000000Z",
  decided_by: null,
  decided_at: null,
  note: null,
  expires_at: null,
  ended_at: null,
  mine: false,
};

/** The same, approved for eight hours, seen by its requester. */
export const approved: Opening = {
  ...requested,
  state: "approved",
  decided_by: "approver@example.com",
  decided_at: "2026-11-02T10:00:00.000000Z",
  expires_at: "2026-11-02T18:00:00.000000Z",
  mine: true,
};
