import { describe, expect, it } from "vitest";
import {
  AUDITOR,
  isAdmin,
  mayApprove,
  mayAudit,
  mayChange,
  mayReadOpenings,
  mayRequestOpenings,
} from "../roles";
import type { Space } from "../types";

describe("isAdmin", () => {
  it.each<[string, string[], boolean]>([
    ["AnAdmin", ["employee", "aisolate-admin"], true],
    // The realm's developer role is gone: a space names its developers.
    ["TheDroppedDeveloperRole", ["aisolate-developer", "default-roles-acme"], false],
    ["AnotherAisolateRole", ["aisolate-reader"], false],
  ])("given%s_whenChecked_thenAdminOnlyForTheAdminRole", (_, roles, expected) => {
    // Arrange / Act
    const admin = isAdmin(roles);

    // Assert
    expect(admin).toBe(expected);
  });
});

describe("mayAudit", () => {
  it.each<[string, string[], boolean]>([
    ["AnAdmin", ["aisolate-admin"], true],
    ["AnAuditor", [AUDITOR], true],
    ["AUserWithoutAnAisolateRole", ["default-roles-acme"], false],
  ])("given%s_whenChecked_thenEveryAuditOnlyForAdminsAndAuditors", (_, roles, expected) => {
    // Arrange / Act
    const may = mayAudit(roles);

    // Assert
    expect(may).toBe(expected);
  });
});

describe("mayChange", () => {
  it.each<[Space["caller_role"], boolean, boolean]>([
    ["admin", false, true],
    ["admin", true, true],
    // A developer reads the space's own developers, roles, LLM and data sources; its airlocks are theirs
    ["developer", false, false],
    ["developer", true, true],
    [null, true, false],
  ])(
    "givenCallerRole_%s_inAirlock_%s_whenChecked_thenMayChange_%s",
    (role, inAirlock, expected) => {
      // Arrange
      const space = { caller_role: role } as Space;

      // Act
      const may = mayChange(space, inAirlock);

      // Assert
      expect(may).toBe(expected);
    },
  );
});

describe("who may approve, request and read openings", () => {
  // The realm's role names, written out: a constant renamed by mistake must fail here.
  it.each<[string, string[], { approve: boolean; request: boolean; read: boolean }]>([
    ["NoRole", ["default-roles-acme"], { approve: false, request: false, read: false }],
    // The admin reads the requests and their record, and requests nothing.
    ["AnAdmin", ["aisolate-admin"], { approve: false, request: false, read: true }],
    ["AnAuditor", ["aisolate-auditor"], { approve: false, request: true, read: true }],
    // An approver decides and reads the requests, and reads no line.
    ["AnApprover", ["aisolate-audit-approver"], { approve: true, request: false, read: true }],
    [
      "BothAnAuditorAndAnApprover",
      ["aisolate-auditor", "aisolate-audit-approver"],
      { approve: true, request: true, read: true },
    ],
  ])("given%s_whenChecked_thenWhatTheyMayDoWithOpenings", (_, roles, expected) => {
    // Arrange / Act
    const may = {
      approve: mayApprove(roles),
      request: mayRequestOpenings(roles),
      read: mayReadOpenings(roles),
    };

    // Assert
    expect(may).toEqual(expected);
  });
});
