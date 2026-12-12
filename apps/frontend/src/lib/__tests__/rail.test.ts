import { describe, expect, it } from "vitest";
import {
  approvesOnly,
  auditsOnly,
  buildsOnly,
  openingsSectionsOf,
  railOf,
  redirectOf,
  trailOf,
} from "../rail";
import type { Overview } from "../useOverview";
import { airlockOf, spaceOf } from "./airlock.fixture";

const space = (id: string, name = id) => spaceOf({ id, name });

const airlock = (id: string, spaceId: string, name = id) =>
  airlockOf({ id, space_id: spaceId, name });

const SPACE = "/spaces/acme";
const AIRLOCK = `${SPACE}/airlocks/hr`;

describe("railOf", () => {
  it.each([
    ["/", "top", "dashboard"],
    ["/spaces", "top", "spaces"],
    ["/spaces/new", "top", "spaces"],
    [SPACE, "space", "space"],
    [`${SPACE}/airlocks`, "space", "airlocks"],
    [`${SPACE}/airlocks/new`, "space", "airlocks"],
    [AIRLOCK, "airlock", "airlock"],
    [`${AIRLOCK}/versions`, "airlock", "versions"],
    // A version's pages light Versions, as its list does.
    [`${AIRLOCK}/versions/new`, "airlock", "versions"],
    [`${AIRLOCK}/versions/v1/tools`, "airlock", "versions"],
    [`${AIRLOCK}/llms/new`, "airlock", "llms"],
    // The space's publication requests and their reviews are the space's, no section's.
    [`${SPACE}/requests`, "space", "space"],
    [`${SPACE}/requests/hr/trial`, "space", "space"],
  ])("givenPath_%s_whenRailOf_thenContext_%s_andOnlyRow_%s_isLit", (path, context, litKey) => {
    // Arrange / Act
    const rail = railOf(path, null);

    // Assert
    expect(rail.context).toBe(context);
    expect(rail.rows.filter((r) => r.lit).map((r) => r.key)).toEqual([litKey]);
  });

  it.each([
    [
      "/",
      null,
      [
        ["dashboard", "/", "Dashboard", "home"],
        ["spaces", "/spaces", "Spaces", "spaces"],
      ],
    ],
    [
      SPACE,
      "Space",
      [
        ["space", SPACE, "acme", null],
        ["airlocks", `${SPACE}/airlocks`, "Airlocks", "airlocks"],
        ["llms", `${SPACE}/llms`, "Models", "llm"],
        ["data-sources", `${SPACE}/data-sources`, "Data sources", "data-sources"],
      ],
    ],
    [
      AIRLOCK,
      "Airlock",
      [
        ["airlock", AIRLOCK, "hr", null],
        ["versions", `${AIRLOCK}/versions`, "Versions", "versions"],
        ["llms", `${AIRLOCK}/llms`, "Models", "llm"],
        ["data-sources", `${AIRLOCK}/data-sources`, "Data sources", "data-sources"],
      ],
    ],
  ])(
    "givenPath_%s_whenRailOf_thenLabel_%s_andTheRowsLinkToTheContextsPages",
    (path, label, rows) => {
      // Arrange / Act
      const rail = railOf(path, null);

      // Assert
      expect(rail.label).toBe(label);
      expect(rail.rows.map((r) => [r.key, r.href, r.label, r.icon])).toEqual(rows);
    },
  );

  it("givenOverview_whenRailOf_thenEntityRowCarriesTheName", () => {
    // Arrange: both spaces hold an airlock `hr`; only acme's names this rail
    const overview: Overview = {
      spaces: [space("acme", "Acme"), space("finance", "Finance")],
      airlocks: [airlock("hr", "finance", "Finance HR"), airlock("hr", "acme", "HR")],
      buildSpaces: [],
    };

    // Act
    const inSpace = railOf(SPACE, overview).rows[0];
    const inAirlock = railOf(AIRLOCK, overview).rows[0];

    // Assert
    expect(inSpace.entity).toEqual({ id: "acme", name: "Acme" });
    expect(inSpace.label).toBe("Acme");
    expect(inAirlock.entity).toEqual({ id: "hr", name: "HR" });
    expect(inAirlock.label).toBe("HR");
  });
});

describe("trailOf", () => {
  const overview: Overview = {
    spaces: [space("acme", "Acme")],
    airlocks: [airlock("hr", "acme", "HR")],
    buildSpaces: [],
  };
  const S = ["Spaces", "/spaces"];
  const R = ["Acme", SPACE];
  const A = ["Airlocks", `${SPACE}/airlocks`];
  const H = ["HR", AIRLOCK];
  const M = ["Monitoring", "/monitoring"];

  it.each([
    ["/", [["Dashboard"]], true],
    ["/spaces", [["Spaces"]], false],
    ["/spaces/new", [S, ["New space"]], false],
    [SPACE, [S, ["Acme"]], false],
    [`${SPACE}/airlocks`, [S, R, ["Airlocks"]], false],
    [`${SPACE}/airlocks/new`, [S, R, A, ["New airlock"]], false],
    [`${AIRLOCK}/llms`, [S, R, A, H, ["Models"]], false],
    [`${AIRLOCK}/versions`, [S, R, A, H, ["Versions"]], false],
    [`${AIRLOCK}/versions/new`, [S, R, A, H, ["New version"]], false],
    // The version's tabs name themselves on the page: its crumb is the version alone.
    [`${AIRLOCK}/versions/v1`, [S, R, A, H, ["v1"]], false],
    [`${AIRLOCK}/versions/v1/tools`, [S, R, A, H, ["v1"]], false],
    [`${SPACE}/llms/new`, [S, R, ["Models", `${SPACE}/llms`], ["Add model"]], false],
    [
      `${AIRLOCK}/llms/granite/edit`,
      [S, R, A, H, ["Models", `${AIRLOCK}/llms`], ["Edit model"]],
      false,
    ],
    ["/llms", [["Models"]], false],
    ["/llms/new", [["Models", "/llms"], ["Add model"]], false],
    ["/llms/granite/edit", [["Models", "/llms"], ["Edit model"]], false],
    ["/data-sources", [["Data sources"]], false],
    ["/data-sources/new", [["Data sources", "/data-sources"], ["Add data source"]], false],
    [
      `${SPACE}/data-sources/new`,
      [S, R, ["Data sources", `${SPACE}/data-sources`], ["Add data source"]],
      false,
    ],
    [
      `${AIRLOCK}/data-sources/hr_db/edit`,
      [S, R, A, H, ["Data sources", `${AIRLOCK}/data-sources`], ["Edit data source"]],
      false,
    ],
    // A tab of the airlock's alone, which the rail lists no row for.
    [`${AIRLOCK}/tool-servers`, [S, R, A, H, ["Tool servers"]], false],
    [
      `${AIRLOCK}/tool-servers/new`,
      [S, R, A, H, ["Tool servers", `${AIRLOCK}/tool-servers`], ["Add tool server"]],
      false,
    ],
    [
      `${AIRLOCK}/tool-servers/archive/edit`,
      [S, R, A, H, ["Tool servers", `${AIRLOCK}/tool-servers`], ["Edit tool server"]],
      false,
    ],
    ["/monitoring", [M, ["Tracing"]], false],
    ["/monitoring/metrics", [M, ["Metrics"]], false],
    [
      "/monitoring/traces/946b9e0f36ba5d0ea3ce929d0e0e4736",
      [M, ["Tracing", "/monitoring"], ["Trace 946b9e0f…4736"]],
      false,
    ],
    ["/audit", [["Audit"]], false],
    ["/audit/1042", [["Audit", "/audit"], ["Event 1042"]], false],
    ["/builder", [["Build"]], false],
    ["/builder/acme/new", [["Build", "/builder"], ["New version"]], false],
    // A builder reaches no space or airlock page: the version's name ends the trail.
    ["/builder/acme/hr/trial", [["Build", "/builder"], ["trial"]], false],
    [`${SPACE}/requests`, [S, R, ["Publication requests"]], false],
    // A request's review: the version's name ends the trail, as on a version's page.
    [
      `${SPACE}/requests/hr/trial`,
      [S, R, ["Publication requests", `${SPACE}/requests`], ["trial"]],
      false,
    ],
  ])("givenPath_%s_whenTrailOf_thenItsCrumbs", (path, crumbs, heading) => {
    // Arrange / Act
    const trail = trailOf(path, overview);

    // Assert
    expect(trail.crumbs.map((c) => (c.href ? [c.label, c.href] : [c.label]))).toEqual(crumbs);
    expect(trail.heading).toBe(heading);
  });

  it("givenNoOverview_whenTrailOf_thenTheCrumbsCarryTheIds", () => {
    // Arrange / Act: the overview has not arrived yet
    const trail = trailOf(`${AIRLOCK}/llms`, null);

    // Assert
    expect(trail.crumbs.map((c) => c.label)).toEqual([
      "Spaces",
      "acme",
      "Airlocks",
      "hr",
      "Models",
    ]);
  });
});

const ADMIN = {
  admin: true,
  auditor: true,
  developer: false,
  builder: false,
  monitoring: true,
  approver: false,
};
const DEVELOPER = {
  admin: false,
  auditor: false,
  developer: true,
  builder: false,
  monitoring: true,
  approver: false,
};
const AUDITOR = {
  admin: false,
  auditor: true,
  developer: false,
  builder: false,
  monitoring: false,
  approver: false,
};
const USER = {
  admin: false,
  auditor: false,
  developer: false,
  builder: false,
  monitoring: false,
  approver: false,
};
const APPROVER = { ...USER, approver: true };

describe("the top rail by role", () => {
  const BUILDER = { ...USER, builder: true };
  const ALL = ["dashboard", "spaces", "builder", "llms", "data-sources", "monitoring", "audit"];

  it.each([
    ["Admin", ADMIN, [...ALL, "openings"]],
    // A developer reads their spaces' audit, and requests openings for them.
    ["Developer", DEVELOPER, [...ALL, "openings"]],
    ["AuditorAndDeveloper", { ...DEVELOPER, auditor: true }, [...ALL, "openings"]],
    ["AuditorOnly", AUDITOR, ["audit", "openings"]],
    ["UserOnly", USER, ["dashboard", "spaces"]],
  ])("given%s_whenTheTopRailIsShown_thenOnlyTheRowsTheyMayUse", (_, viewer, keys) => {
    // Arrange / Act
    const rail = railOf("/", null, viewer);

    // Assert
    expect(rail.rows.map((r) => r.key)).toEqual(keys);
  });

  it.each([
    ["Admin", ADMIN, false],
    ["Developer", DEVELOPER, false],
    ["AuditorAndDeveloper", { ...DEVELOPER, auditor: true }, false],
    ["AuditorOnly", AUDITOR, true],
    ["UserOnly", USER, false],
  ])("given%s_whenSignedIn_thenLandsOnTheAuditOnlyAsAnAuditorAlone", (_, viewer, expected) => {
    // Arrange / Act
    const only = auditsOnly(viewer);

    // Assert
    expect(only).toBe(expected);
  });

  it.each([
    ["/builder", "builder"],
    ["/audit", "audit"],
    ["/audit/1042", "audit"],
    ["/llms/granite/edit", "llms"],
    ["/data-sources/new", "data-sources"],
    ["/monitoring", "monitoring"],
  ])("givenPath_%s_whenRailOf_thenOnly_%s_isLit", (path, key) => {
    // Arrange / Act
    const rail = railOf(path, null, ADMIN);

    // Assert
    expect(rail.context).toBe("top");
    expect(rail.rows.filter((r) => r.lit).map((r) => r.key)).toEqual([key]);
  });

  const TODAY_AND_BUILD = [
    "Dashboard",
    "Spaces",
    "Build",
    "Models",
    "Data sources",
    "Monitoring",
    "Audit",
  ];

  it.each([
    // The admin and a developer build in every space they see, whether or not a space lists them.
    ["admin", ADMIN, [...TODAY_AND_BUILD, "Openings"]],
    ["developer", DEVELOPER, [...TODAY_AND_BUILD, "Openings"]],
    ["auditor_only", AUDITOR, ["Audit", "Openings"]],
    ["builder_only", BUILDER, ["Build"]],
    ["builder_and_developer", { ...DEVELOPER, builder: true }, [...TODAY_AND_BUILD, "Openings"]],
    // An auditor a space lists as a builder may read both, and nothing else.
    ["auditor_and_builder", { ...AUDITOR, builder: true }, ["Build", "Audit", "Openings"]],
  ])("given_%s_when_rail_built_then_its_rows", (_, viewer, rows) => {
    // Arrange / Act
    const rail = railOf("/", null, viewer);

    // Assert
    expect(rail.rows.map((r) => r.label)).toEqual(rows);
    const build = rail.rows.filter((r) => r.label === "Build");
    expect(build.map((r) => [r.href, r.icon])).toEqual(
      rows.includes("Build") ? [["/builder", "build"]] : [],
    );
  });

  it("given_builder_only_when_asked_then_builds_only", () => {
    // Arrange
    const developerWhoBuilds = { ...DEVELOPER, builder: true };

    // Act
    const builderAlone = buildsOnly(BUILDER);
    const developer = buildsOnly(developerWhoBuilds);

    // Assert
    expect(builderAlone).toBe(true);
    expect(developer).toBe(false);
  });

  it.each([
    ["BuilderAlone", "/spaces/acme", "/builder", BUILDER],
    ["BuilderAlone", "/", "/builder", BUILDER],
    // The segment, not the text: a page that starts with the same letters is no building page.
    ["BuilderAlone", "/builders", "/builder", BUILDER],
    ["BuilderAlone", "/builder", null, BUILDER],
    ["BuilderAlone", "/builder/x", null, BUILDER],
    ["AuditorAlone", "/", "/audit", AUDITOR],
    ["AuditorAlone", "/spaces", null, AUDITOR],
    ["DeveloperWhoBuilds", "/spaces/acme", null, { ...DEVELOPER, builder: true }],
    ["DeveloperWhoBuilds", "/", null, { ...DEVELOPER, builder: true }],
    // Before the overview arrives nobody is known to be anything alone, so nobody moves.
    ["NobodyKnownYet", "/spaces/acme", null, null],
  ])("given%s_at_%s_whenTheShellDecides_thenSentTo_%s", (_, path, to, viewer) => {
    // Arrange / Act
    const sent = redirectOf(path, viewer);

    // Assert
    expect(sent).toBe(to);
  });
});

const OPENINGS = ["openings", "/openings", "Openings", "openings"];

describe("an approver alone has Openings for a rail and lands there", () => {
  it.each([
    ["ApproverAlone", APPROVER, [OPENINGS]],
    // A space lists them as a builder: Build too, as for an auditor alone.
    [
      "ApproverWhomASpaceListsAsABuilder",
      { ...APPROVER, builder: true },
      [["builder", "/builder", "Build", "build"], OPENINGS],
    ],
  ])("given%s_whenTheTopRailIsShown_thenItsRows", (_, viewer, rows) => {
    // Arrange / Act
    const rail = railOf("/", null, viewer);

    // Assert
    expect(rail.rows.map((r) => [r.key, r.href, r.label, r.icon])).toEqual(rows);
  });

  it.each([
    ["ApproverAlone", APPROVER, true],
    ["ApproverWhoBuilds", { ...APPROVER, builder: true }, true],
    // Each of these has a rail of their own, which holds Openings too.
    ["AuditorAndApprover", { ...AUDITOR, approver: true }, false],
    ["AdminAndApprover", { ...ADMIN, approver: true }, false],
    ["DeveloperAndApprover", { ...DEVELOPER, approver: true }, false],
    ["NoApprover", USER, false],
  ])("given%s_whenAsked_thenWhetherTheyApproveAndNothingElse", (_, viewer, expected) => {
    // Arrange / Act
    const only = approvesOnly(viewer);

    // Assert
    expect(only).toBe(expected);
  });

  it.each([
    ["ApproverAlone", "/", "/openings", APPROVER],
    ["ApproverAlone", "/openings", null, APPROVER],
    ["ApproverAlone", "/openings/12", null, APPROVER],
    ["ApproverAlone", "/spaces", null, APPROVER],
    ["ApproverWhoBuilds", "/", "/openings", { ...APPROVER, builder: true }],
    // A builder who approves is no builder alone: the Openings are never taken from them.
    ["ApproverWhoBuilds", "/openings/12", null, { ...APPROVER, builder: true }],
    ["ApproverWhoBuilds", "/builder", null, { ...APPROVER, builder: true }],
    ["AuditorAndApprover", "/", "/audit", { ...AUDITOR, approver: true }],
    ["AdminAndApprover", "/", null, { ...ADMIN, approver: true }],
  ])("given%s_at_%s_whenTheShellDecides_thenSentTo_%s", (_, path, to, viewer) => {
    // Arrange / Act
    const sent = redirectOf(path, viewer);

    // Assert
    expect(sent).toBe(to);
  });
});

describe("an auditor's rail has the Audit and Openings", () => {
  it.each([
    ["AuditorAlone", AUDITOR, ["audit", "openings"]],
    ["AuditorAndApprover", { ...AUDITOR, approver: true }, ["audit", "openings"]],
    [
      "Admin",
      ADMIN,
      ["dashboard", "spaces", "builder", "llms", "data-sources", "monitoring", "audit", "openings"],
    ],
    [
      "DeveloperAndApprover",
      { ...DEVELOPER, approver: true },
      ["dashboard", "spaces", "builder", "llms", "data-sources", "monitoring", "audit", "openings"],
    ],
  ])("given%s_whenTheTopRailIsShown_thenOpeningsComesAfterTheAudit", (_, viewer, keys) => {
    // Arrange / Act
    const rail = railOf("/", null, viewer);

    // Assert
    expect(rail.rows.map((r) => r.key)).toEqual(keys);
    expect(rail.rows.find((r) => r.key === "openings")).toMatchObject({
      href: "/openings",
      label: "Openings",
      icon: "openings",
    });
  });

  it.each(["/openings", "/openings/new", "/openings/12"])(
    "givenPath_%s_whenRailOf_thenOnlyOpeningsIsLit",
    (path) => {
      // Arrange / Act
      const rail = railOf(path, null, AUDITOR);

      // Assert
      expect(rail.context).toBe("top");
      expect(rail.rows.filter((r) => r.lit).map((r) => r.key)).toEqual(["openings"]);
    },
  );
});

describe("a developer's rail has Openings, with My requests alone on its page", () => {
  it.each([
    ["Developer", true, DEVELOPER],
    // Who sees no space develops none: nothing of the openings is theirs.
    ["DeveloperTakenOffEverySpacesList", false, USER],
  ])("given%s_whenTheTopRailIsShown_thenHasOpenings_%s", (_, shown, viewer) => {
    // Arrange / Act
    const keys = railOf("/", null, viewer).rows.map((r) => r.key);

    // Assert
    expect(keys.includes("openings")).toBe(shown);
  });

  it.each([
    ["Developer", DEVELOPER, false, { mine: true, waiting: false, history: false }],
    [
      "DeveloperWhoBuilds",
      { ...DEVELOPER, builder: true },
      false,
      { mine: true, waiting: false, history: false },
    ],
    // The shell counts the admin a developer once a space exists; the admin requests nothing.
    [
      "AdminWhoSeesASpace",
      { ...ADMIN, developer: true },
      false,
      { mine: false, waiting: false, history: true },
    ],
    ["AuditorAlone", AUDITOR, true, { mine: true, waiting: false, history: true }],
    ["ApproverAlone", APPROVER, false, { mine: false, waiting: true, history: true }],
    [
      "DeveloperAndApprover",
      { ...DEVELOPER, approver: true },
      false,
      { mine: true, waiting: true, history: true },
    ],
    [
      "DeveloperTakenOffEverySpacesList",
      USER,
      false,
      { mine: false, waiting: false, history: false },
    ],
  ])("given%s_whenTheOpeningsPageIsShown_thenItsSections", (_, viewer, requester, sections) => {
    // Arrange / Act
    const shown = openingsSectionsOf(viewer, requester);

    // Assert
    expect(shown).toEqual(sections);
  });
});

describe("the trail names openings", () => {
  it.each([
    ["/openings", [["Openings"]]],
    ["/openings/new", [["Openings", "/openings"], ["New request"]]],
    ["/openings/12", [["Openings", "/openings"], ["Opening 12"]]],
  ])("givenPath_%s_whenTrailOf_thenItsCrumbs", (path, crumbs) => {
    // Arrange / Act
    const trail = trailOf(path, null);

    // Assert
    expect(trail.crumbs.map((c) => (c.href ? [c.label, c.href] : [c.label]))).toEqual(crumbs);
    expect(trail.heading).toBe(false);
  });
});
