"use client";

import { displayName } from "@aisolate/ui";
import type { User } from "oidc-client-ts";
import { createContext, useContext, type ReactNode } from "react";
import { rolesOf } from "@/lib/auth";
import { isAdmin, mayApprove, mayAudit, mayRequestOpenings } from "@/lib/roles";

/**
 * `admin` creates spaces; what one may do inside a space is the space's `caller_role`. `approver`
 * decides the requests of openings; `requester` is the auditor role itself, which requests for any
 * space. A space's developer requests for that space too, which no role tells: mayRequestFor over
 * `roles` and the space.
 */
type Session = {
  name: string;
  email: string | null;
  roles: readonly string[];
  admin: boolean;
  auditor: boolean;
  approver: boolean;
  requester: boolean;
};

const SessionContext = createContext<Session | null>(null);

function sessionOf(user: User): Session {
  const roles = rolesOf(user);
  return {
    name: displayName(user),
    email: user.profile.email ?? null,
    roles,
    admin: isAdmin(roles),
    auditor: mayAudit(roles),
    approver: mayApprove(roles),
    requester: mayRequestOpenings(roles),
  };
}

export function SessionProvider({ user, children }: { user: User; children: ReactNode }) {
  return <SessionContext value={sessionOf(user)}>{children}</SessionContext>;
}

/** The signed-in user; only the UI shell provides one, so a page outside it fails loudly. */
export function useSession(): Session {
  const session = useContext(SessionContext);
  if (!session) throw new Error("useSession() called outside the UI shell");
  return session;
}
