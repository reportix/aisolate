import type { Space } from "./types";

const ADMIN = "aisolate-admin";
/** Reads the audit and requests openings of a person's audit text; changes nothing. */
export const AUDITOR = "aisolate-auditor";
/** Decides the requests of openings, never their own, and reads no line. */
export const APPROVER = "aisolate-audit-approver";

/** The platform admin: creates spaces and names their developers and roles. */
export const isAdmin = (roles: readonly string[]) => roles.includes(ADMIN);

/** Who reads every space's audit; a developer reads the audit of the spaces they see as well. */
export const mayAudit = (roles: readonly string[]) => isAdmin(roles) || roles.includes(AUDITOR);

export const mayApprove = (roles: readonly string[]) => roles.includes(APPROVER);

/** The auditor role itself: the admin reads no more than an auditor, and requests nothing. */
export const mayRequestOpenings = (roles: readonly string[]) => roles.includes(AUDITOR);

/**
 * Who requests an opening for a line of `space`: the auditor role, for any space; a developer of
 * it, by its list. The AIsolate UI shows the admin as `admin` in every space, so the admin requests
 * for none, even one whose list names them.
 */
export const mayRequestFor = (roles: readonly string[], space: Space | null) =>
  mayRequestOpenings(roles) || space?.caller_role === "developer";

/**
 * The spaces a request may name, of those the caller sees: null for any space, or every space at
 * once, for the auditor role, which an auditor who develops a space requests with too; else the
 * ones they develop.
 */
export const requestableSpaces = (roles: readonly string[], spaces: readonly Space[]) =>
  mayRequestOpenings(roles) ? null : spaces.filter((s) => mayRequestFor(roles, s)).map((s) => s.id);

/** Who reads the requests and their record: the admin, an auditor and an approver. */
export const mayReadOpenings = (roles: readonly string[]) =>
  isAdmin(roles) || roles.includes(AUDITOR) || mayApprove(roles);

/**
 * What the backend lets the caller change in this space: its own developers, roles, LLM and data sources are
 * the admin's; its airlocks and their parts its developers' too.
 */
export const mayChange = (space: Space | null, inAirlock: boolean) =>
  space?.caller_role === "admin" || (inAirlock && space?.caller_role === "developer");
