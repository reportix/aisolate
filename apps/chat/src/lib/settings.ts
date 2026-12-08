import type { AirlockListing, AirlockVersion } from "./api";
import { AIRLOCK_ID } from "./config";
import { env } from "./env";

/**
 * Where the chat talks to: AIsolate's URL, the deployed airlock, and which of its versions by name.
 * `version` "" is unset: the airlock's newest, resolved once its versions are known.
 */
export type Settings = {
  aisolateUrl: string;
  airlockId: string;
  version: string;
};

const KEY = "aisolate.settings";

export function defaultSettings(): Settings {
  return {
    aisolateUrl: env.aisolateUrl,
    airlockId: env.airlockId,
    version: "",
  };
}

export function loadSettings(storage: Storage | undefined = safeStorage()): Settings {
  const defaults = defaultSettings();
  try {
    const raw = storage?.getItem(KEY);
    if (!raw) return defaults;
    const parsed = JSON.parse(raw) as Partial<Settings>;
    // Field by field: a key an older image stored is dropped, never kept.
    return {
      // Always the install's: Settings has no field for it, so a stored one would stick for good.
      aisolateUrl: defaults.aisolateUrl,
      airlockId: typeof parsed.airlockId === "string" ? parsed.airlockId : defaults.airlockId,
      version: typeof parsed.version === "string" ? parsed.version : defaults.version,
    };
  } catch {
    return defaults;
  }
}

/**
 * The airlock and the version a link names, `?airlock=acme-hr&version=trial`: the AIsolate UI's Try
 * it opens a version so. An airlock named alone is its newest version, not one of the same name the
 * stored airlock has; a version without its airlock, or a blank value, names nothing.
 */
export function fromQuery(search: string): Partial<Settings> {
  const query = new URLSearchParams(search);
  const airlockId = query.get("airlock");
  return airlockId ? { airlockId, version: query.get("version") ?? "" } : {};
}

/** The backend's rule for a version's name (`VERSION_LABEL`); an airlock's id is `AIRLOCK_ID`'s. */
const VERSION_NAME = /^[a-z0-9]([a-z0-9-]{0,29}[a-z0-9])?$/;

/**
 * What a link makes of the settings once the chat knows what it lists for the person signed in: the
 * airlock and the version it names when listed, else the stored ones and, in plain words, why the
 * link cannot be followed. Never another version in silence: a version that does not run, or one
 * whose testers do not hold the person, is not listed, and the chat's newest would answer for it.
 *
 * @param link as fromQuery reads it; {} for none
 */
export function followLink(
  stored: Settings,
  link: Partial<Settings>,
  listing: AirlockListing[],
): { settings: Settings; followed: boolean; notice: string | null } {
  const { airlockId, version = "" } = link;
  if (!airlockId) return { settings: stored, followed: false, notice: null };
  const airlock = listing.find((a) => a.id === airlockId);
  // Named alone, an airlock is its newest version: any the chat lists for the person.
  const listed = airlock && (!version || airlock.versions.some((v) => v.version === version));
  if (listed) return { settings: { ...stored, airlockId, version }, followed: true, notice: null };
  // A link is anyone's to write: what it says is repeated only when it has the shape of a name.
  const named = AIRLOCK_ID.test(airlockId) && (!version || VERSION_NAME.test(version));
  // The chat cannot tell the causes apart, so the sentence holds for each: a version that does not
  // run, an airlock that does not admit the person (its own builder included), a person on none of
  // its testers.
  const notice = !named
    ? "This link names no airlock or version this chat can ask."
    : version
      ? `This link names version ${version} of ${airlockId}, which you cannot ask: it is not running, its airlock does not admit you, or you are not one of its testers.`
      : `This link names ${airlockId}, which you cannot ask: it is not running, or it does not admit you.`;
  return { settings: stored, followed: false, notice };
}

/**
 * The address once its link was taken: without `airlock` and `version`, the rest kept, so a reload
 * does not take the link again and close the chat it opened.
 */
export function withoutLink(href: string): string {
  const url = new URL(href);
  url.searchParams.delete("airlock");
  url.searchParams.delete("version");
  return url.toString();
}

const LINK_KEY = "aisolate.link";

/**
 * Keeps what the address names for this tab, so a sign-in, whose redirect comes back to the chat
 * without the query, does not lose it.
 */
export function keepLink(search: string, session: Storage | undefined = safeSession()): void {
  const { airlockId, version = "" } = fromQuery(search);
  if (!airlockId) return;
  try {
    // As a query, read back by fromQuery like the address.
    session?.setItem(LINK_KEY, `${new URLSearchParams({ airlock: airlockId, version })}`);
  } catch {
    // No storage: a link that needs a sign-in first is lost, as it was before.
  }
}

/**
 * The link to follow, once: the address's, else the one kept before a sign-in, which is forgotten
 * either way; {} for none.
 */
export function takeLink(
  search: string,
  session: Storage | undefined = safeSession(),
): Partial<Settings> {
  let kept: Partial<Settings> = {};
  try {
    const raw = session?.getItem(LINK_KEY);
    session?.removeItem(LINK_KEY);
    if (raw) kept = fromQuery(raw);
  } catch {
    // A kept link that cannot be read is none.
  }
  const asked = fromQuery(search);
  return asked.airlockId ? asked : kept;
}

export function saveSettings(
  settings: Settings,
  storage: Storage | undefined = safeStorage(),
): void {
  try {
    storage?.setItem(KEY, JSON.stringify(settings));
  } catch {
    // Private mode or blocked storage: the settings live for this page only.
  }
}

function safeStorage(): Storage | undefined {
  try {
    return typeof window === "undefined" ? undefined : window.localStorage;
  } catch {
    return undefined;
  }
}

function safeSession(): Storage | undefined {
  try {
    return typeof window === "undefined" ? undefined : window.sessionStorage;
  } catch {
    return undefined;
  }
}

// A tiny external store so components read settings with useSyncExternalStore: no setState in
// effects, and hydration uses the install's defaults before the browser value takes over.
let snapshot: Settings | null = null;
// Built on first use, not at import: the install's defaults are in only once ConfigGate filled them.
let serverSnapshot: Settings | null = null;
const listeners = new Set<() => void>();

export const settingsStore = {
  subscribe(listener: () => void) {
    listeners.add(listener);
    return () => void listeners.delete(listener);
  },
  getSnapshot(): Settings {
    return (snapshot ??= loadSettings());
  },
  getServerSnapshot(): Settings {
    return (serverSnapshot ??= defaultSettings());
  },
  set(next: Settings) {
    saveSettings(next);
    snapshot = next;
    listeners.forEach((l) => l());
  },
};

/**
 * The airlock the chat should talk to: the configured one if AIsolate still admits it, else the only
 * one there is, else nothing (the user must choose).
 */
export function pickAirlock(configured: string, available: AirlockListing[]): string {
  if (available.some((a) => a.id === configured)) return configured;
  return available.length === 1 ? available[0].id : "";
}

/**
 * The (airlock, version) the chat should talk to: the airlock as `pickAirlock` says; of its versions
 * the configured one while the airlock still lists it, else the newest, else nothing.
 */
export function pickAirlockVersion(
  configured: Pick<Settings, "airlockId" | "version">,
  available: AirlockListing[],
): Pick<Settings, "airlockId" | "version"> {
  const airlockId = pickAirlock(configured.airlockId, available);
  const versions = available.find((a) => a.id === airlockId)?.versions ?? [];
  const kept =
    airlockId === configured.airlockId && versions.some((v) => v.version === configured.version);
  return { airlockId, version: kept ? configured.version : newest(versions) };
}

/**
 * Which version an open chat talks to: always its own, never another in silence. Its own may no
 * longer be listed for the person signed in once the listing is read again (at the token's renewal
 * or any other time): a draft stopped, withdrawn or made Invalid, or the person taken off its
 * testers, all look the same from here. The chat then keeps it, says so, and answers nothing until
 * the person picks another of the airlock's versions. A chat stored without a version, from before
 * airlocks had them, talks to its airlock's newest; an airlock that is gone has its own notice.
 */
export function openChatVersion(
  chat: Pick<Settings, "airlockId" | "version">,
  listing: AirlockListing[],
): { version: string; notice: string | null } {
  const airlock = listing.find((a) => a.id === chat.airlockId);
  if (!airlock) return { version: chat.version, notice: null };
  if (!chat.version) return { version: newest(airlock.versions), notice: null };
  if (airlock.versions.some((v) => v.version === chat.version)) {
    return { version: chat.version, notice: null };
  }
  return {
    version: chat.version,
    notice: `Version ${chat.version} of ${airlock.name} is no longer available to you: it is not running, or you are not one of its testers. Choose another of its versions to go on.`,
  };
}

// Version names are slugs (a-z, 0-9, -), on which a numeric collation is libs/config's
// VERSION_ORDER: digit runs compare by value, so v10 is newer than v9, the rest character by character.
const byVersion = new Intl.Collator("en", { numeric: true }).compare;

function newest(versions: AirlockVersion[]): string {
  return (
    versions
      .map((v) => v.version)
      .sort(byVersion)
      .at(-1) ?? ""
  );
}
