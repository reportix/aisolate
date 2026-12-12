import { shortId } from "./text";
import type { Overview } from "./useOverview";

type RailContext = "top" | "space" | "airlock";
export type RailIcon =
  | "home"
  | "spaces"
  | "build"
  | "audit"
  | "airlocks"
  | "versions"
  | "llm"
  | "data-sources"
  | "monitoring"
  | "openings";

export type RailRow = {
  key: string;
  href: string;
  label: string;
  icon: RailIcon | null;
  lit: boolean;
  /** The space's or airlock's own row: its tile stands where the icon would. */
  entity?: { id: string; name: string };
};

export type Rail = { context: RailContext; label: "Space" | "Airlock" | null; rows: RailRow[] };

/** A section's key is also the path segment it lives at, under its space or airlock. */
const SECTIONS = {
  airlocks: { label: "Airlocks", icon: "airlocks" },
  versions: { label: "Versions", icon: "versions" },
  llms: { label: "Models", icon: "llm" },
  "data-sources": { label: "Data sources", icon: "data-sources" },
} as const satisfies Record<string, { label: string; icon: RailIcon }>;

type Section = keyof typeof SECTIONS;

const SPACE_SECTIONS: Section[] = ["airlocks", "llms", "data-sources"];
const AIRLOCK_SECTIONS: Section[] = ["versions", "llms", "data-sources"];

/**
 * A tab of the airlock's page the rail lists no row for, by its path segment: its crumb's words.
 * Only an airlock has tool servers.
 */
const TABS = { "tool-servers": "Tool servers" } as const satisfies Record<string, string>;

type Tab = keyof typeof TABS;

/** What an add or edit page of a section or tab is about: "Add model", "Edit data source". */
const NOUNS: Partial<Record<Section | Tab, string>> = {
  llms: "model",
  "data-sources": "data source",
  "tool-servers": "tool server",
};

/**
 * Who is signed in: `admin`, `auditor` and `approver` from the realm's roles (the admin audits
 * too), `developer` when they see a space, `builder` when they build in one (a space's builder, its
 * developer or the admin), `monitoring` when the install has a view of it for them.
 */
export type Viewer = {
  admin: boolean;
  auditor: boolean;
  developer: boolean;
  builder: boolean;
  monitoring: boolean;
  approver: boolean;
};

const NOBODY: Viewer = {
  admin: false,
  auditor: false,
  developer: false,
  builder: false,
  monitoring: false,
  approver: false,
};

/**
 * An auditor and nothing else: the audit and the openings are all they may read, so they are their
 * whole rail.
 */
export const auditsOnly = (v: Viewer) => v.auditor && !v.admin && !v.developer;

/**
 * An approver who is no admin, developer or auditor: the openings are all they may read, so
 * Openings is their whole rail (and Build when a space lists them as a builder).
 */
export const approvesOnly = (v: Viewer) => v.approver && !v.admin && !v.developer && !v.auditor;

/**
 * A builder who is no admin, developer, auditor or approver: the building pages are all they may
 * read, so Build is their whole rail and every other page sends them there.
 */
export const buildsOnly = (v: Viewer) =>
  v.builder && !v.admin && !v.developer && !v.auditor && !v.approver;

/** As mayReadOpenings: the admin, an auditor, an approver. */
const readsOpenings = (v: Pick<Viewer, "admin" | "auditor" | "approver">) =>
  v.admin || v.auditor || v.approver;

/** The sections of the Openings page, each for who has it. */
export type OpeningsSections = { mine: boolean; waiting: boolean; history: boolean };

/**
 * What the Openings page shows a viewer: their own requests to a requester (the auditor role
 * itself, `requester`) or a space's developer, those waiting for their decision to an approver, and
 * every request with the record to the openings' readers alone. The admin, whom the shell counts a
 * developer once a space exists, requests nothing, so has no requests of their own.
 */
export const openingsSectionsOf = (
  v: Pick<Viewer, "admin" | "auditor" | "developer" | "approver">,
  requester: boolean,
): OpeningsSections => ({
  mine: requester || (v.developer && !v.admin),
  waiting: v.approver,
  history: readsOpenings(v),
});

/**
 * Where the shell sends a viewer from `pathname`, or null to leave them there: an auditor alone
 * from the dashboard to the Audit, an approver alone to the Openings, a builder alone from any page
 * but the building pages to Build. Null too while the viewer is not known (the overview says who
 * develops and who builds), so a developer is never sent away before their spaces arrive.
 */
export function redirectOf(
  pathname: string,
  viewer: Viewer | null,
): "/audit" | "/openings" | "/builder" | null {
  if (!viewer) return null;
  if (auditsOnly(viewer) && pathname === "/") return "/audit";
  if (approvesOnly(viewer) && pathname === "/") return "/openings";
  if (buildsOnly(viewer) && pathname.split("/")[1] !== "builder") return "/builder";
  return null;
}

/**
 * Dashboard, Spaces, then for who may use them Build, AIsolate's Models and Data sources,
 * Monitoring, the Audit and Openings (a developer has it for their own requests); a builder alone
 * sees Build only, an auditor alone the Audit and Openings, an approver alone Openings (each with
 * Build when a space lists them as a builder). Each is lit anywhere under its path.
 */
function topRows(pathname: string, v: Viewer): RailRow[] {
  const root = pathname.split("/").filter(Boolean)[0];
  const row = (key: string, label: string, icon: RailIcon): RailRow => ({
    key,
    href: `/${key}`,
    label,
    icon,
    lit: root === key,
  });
  // Its pages live under /builder: a source directory named build is taken for build output.
  const build = row("builder", "Build", "build");
  const audit = row("audit", "Audit", "audit");
  const openings = row("openings", "Openings", "openings");
  const building = v.builder ? [build] : [];
  if (buildsOnly(v)) return [build];
  if (auditsOnly(v)) return [...building, audit, openings];
  if (approvesOnly(v)) return [...building, openings];
  return [
    { key: "dashboard", href: "/", label: "Dashboard", icon: "home", lit: !root },
    row("spaces", "Spaces", "spaces"),
    // The admin and a developer build in every space they see, whether or not one lists them.
    ...(v.admin || v.developer
      ? [build, row("llms", "Models", "llm"), row("data-sources", "Data sources", "data-sources")]
      : []),
    ...(v.monitoring ? [row("monitoring", "Monitoring", "monitoring")] : []),
    ...(v.auditor || v.developer ? [audit] : []),
    ...(readsOpenings(v) || v.developer ? [openings] : []),
  ];
}

/** The entity's row, then its sections under it; the entity row is lit when no section is. */
function contextRail(
  context: "space" | "airlock",
  base: string,
  entity: { id: string; name: string },
  sections: Section[],
  segment: string | undefined,
): Rail {
  const current = sections.find((s) => s === segment);
  return {
    context,
    label: context === "space" ? "Space" : "Airlock",
    rows: [
      { key: context, href: base, label: entity.name, icon: null, lit: !current, entity },
      ...sections.map((s) => ({
        key: s,
        href: `${base}/${s}`,
        label: SECTIONS[s].label,
        icon: SECTIONS[s].icon,
        lit: s === current,
      })),
    ],
  };
}

/**
 * The rail a path shows: one context per level. Top (Dashboard, Spaces, Build, Models, Data
 * sources, Monitoring, Audit, Openings), a space (its row, then Airlocks, Models, Data sources) or
 * an airlock (its row, then Versions, Models, Data sources; a version's pages light Versions).
 * Entity rows carry the name from the overview, the id until it arrives.
 */
export function railOf(pathname: string, overview: Overview | null, viewer: Viewer = NOBODY): Rail {
  const [root, spaceId, segment, airlockId, section] = pathname.split("/").filter(Boolean);
  if (root !== "spaces" || !spaceId || spaceId === "new") {
    return { context: "top", label: null, rows: topRows(pathname, viewer) };
  }
  // An airlock id is only unique within its space; `new` is the create page, not an airlock.
  if (segment === "airlocks" && airlockId && airlockId !== "new") {
    const airlock = overview?.airlocks.find((a) => a.space_id === spaceId && a.id === airlockId);
    const entity = { id: airlockId, name: airlock?.name || airlockId };
    return contextRail(
      "airlock",
      `/spaces/${spaceId}/airlocks/${airlockId}`,
      entity,
      AIRLOCK_SECTIONS,
      section,
    );
  }
  const entity = {
    id: spaceId,
    name: overview?.spaces.find((s) => s.id === spaceId)?.name || spaceId,
  };
  return contextRail("space", `/spaces/${spaceId}`, entity, SPACE_SECTIONS, segment);
}

export type Crumb = { label: string; href?: string };
/** What the top bar shows; `heading` on the dashboard, whose last crumb is its only title. */
export type Trail = { crumbs: Crumb[]; heading: boolean };

/**
 * The top bar's trail for a path, read from it as the rail is: Spaces › space [› Airlocks ›
 * airlock [› version]] › section › form, Spaces › space › Publication requests [› version],
 * AIsolate's Models or Data sources › form, Build › version, or Openings › a request; names from
 * the overview, ids until it arrives. Every page but the dashboard has a title
 * of its own, so only the dashboard's crumb is its heading. A trace's crumb is its id cut to its
 * ends, as its title.
 */
export function trailOf(pathname: string, overview: Overview | null): Trail {
  const [root, spaceId, ...rest] = pathname.split("/").filter(Boolean);
  if (root === "monitoring") {
    const top = { label: "Monitoring", href: "/monitoring" };
    if (spaceId === "metrics") return { crumbs: [top, { label: "Metrics" }], heading: false };
    if (spaceId !== "traces" || !rest[0])
      return { crumbs: [top, { label: "Tracing" }], heading: false };
    return {
      crumbs: [
        top,
        { label: "Tracing", href: "/monitoring" },
        { label: `Trace ${shortId(rest[0])}` },
      ],
      heading: false,
    };
  }
  if (root === "audit") {
    return {
      crumbs: spaceId
        ? [{ label: "Audit", href: "/audit" }, { label: `Event ${spaceId}` }]
        : [{ label: "Audit" }],
      heading: false,
    };
  }
  if (root === "openings") {
    if (!spaceId) return { crumbs: [{ label: "Openings" }], heading: false };
    const last = spaceId === "new" ? "New request" : `Opening ${spaceId}`;
    return { crumbs: [{ label: "Openings", href: "/openings" }, { label: last }], heading: false };
  }
  if (root === "llms" || root === "data-sources") {
    return sectionTrail([], "", root, spaceId ? [spaceId, ...rest] : []);
  }
  if (root === "builder") {
    // A builder reaches no space or airlock page, so none is a crumb: Build, then the version.
    if (!spaceId) return { crumbs: [{ label: "Build" }], heading: false };
    const last = rest[0] === "new" ? "New version" : (rest[1] ?? spaceId);
    return { crumbs: [{ label: "Build", href: "/builder" }, { label: last }], heading: false };
  }
  if (root !== "spaces") return { crumbs: [{ label: "Dashboard" }], heading: true };
  if (!spaceId) return { crumbs: [{ label: "Spaces" }], heading: false };
  const crumbs: Crumb[] = [{ label: "Spaces", href: "/spaces" }];
  const end = (label: string) => ({ crumbs: [...crumbs, { label }], heading: false });
  if (spaceId === "new") return end("New space");

  let base = `/spaces/${spaceId}`;
  crumbs.push({
    label: overview?.spaces.find((s) => s.id === spaceId)?.name || spaceId,
    href: base,
  });
  let [segment, ...tail] = rest;
  if (segment === "airlocks") {
    const [airlockId, ...after] = tail;
    if (!airlockId) return end("Airlocks");
    crumbs.push({ label: "Airlocks", href: `${base}/airlocks` });
    if (airlockId === "new") return end("New airlock");
    base += `/airlocks/${airlockId}`;
    const airlock = overview?.airlocks.find((a) => a.space_id === spaceId && a.id === airlockId);
    crumbs.push({ label: airlock?.name || airlockId, href: base });
    [segment, ...tail] = after;
  }
  // The entity's own page: its crumb ends the trail, unlinked.
  if (!segment) return end(crumbs.pop()!.label);
  // The space's publication requests, then one request's review, ended by the version's name.
  if (segment === "requests") {
    if (tail.length === 0) return end("Publication requests");
    crumbs.push({ label: "Publication requests", href: `${base}/requests` });
    return end(tail[1] ?? tail[0]);
  }
  // A version's page, any of its tabs, or the new one: the version's name ends the trail.
  if (segment === "versions" && tail.length > 0) {
    return end(tail[0] === "new" ? "New version" : tail[0]);
  }
  return sectionTrail(crumbs, base, segment, tail);
}

/** A section's crumb under `base`, then its add or edit page's. */
function sectionTrail(crumbs: Crumb[], base: string, segment: string, tail: string[]): Trail {
  const label = SECTIONS[segment as Section]?.label ?? TABS[segment as Tab] ?? segment;
  const end = (last: string) => ({ crumbs: [...crumbs, { label: last }], heading: false });
  if (tail.length === 0) return end(label);
  crumbs = [...crumbs, { label, href: `${base}/${segment}` }];
  const noun = NOUNS[segment as Section | Tab] ?? segment;
  return end(`${tail[0] === "new" ? "Add" : "Edit"} ${noun}`);
}
