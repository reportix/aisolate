import type { AirlockListing } from "@/lib/api";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  followLink,
  fromQuery,
  keepLink,
  loadSettings,
  pickAirlock,
  pickAirlockVersion,
  saveSettings,
  takeLink,
} from "../settings";

function memoryStorage(): Storage {
  const map = new Map<string, string>();
  return {
    get length() {
      return map.size;
    },
    clear: () => map.clear(),
    getItem: (k) => map.get(k) ?? null,
    key: (i) => [...map.keys()][i] ?? null,
    removeItem: (k) => void map.delete(k),
    setItem: (k, v) => void map.set(k, v),
  };
}

describe("settings", () => {
  beforeEach(() => {
    vi.stubEnv("NEXT_PUBLIC_AISOLATE_URL", "http://localhost:8080");
    vi.stubEnv("NEXT_PUBLIC_AISOLATE_AIRLOCK_ID", "acme-hr");
  });
  afterEach(() => vi.unstubAllEnvs());

  it("givenNothingStored_whenLoaded_thenTheEnvironmentDefaults", () => {
    // Arrange
    const storage = memoryStorage();
    // Act
    const s = loadSettings(storage);
    // Assert
    expect(s).toEqual({ aisolateUrl: "http://localhost:8080", airlockId: "acme-hr", version: "" });
  });

  it("givenSavedSettings_whenLoaded_thenTheAirlockAndVersionRoundTripWithTheEnvironmentsUrl", () => {
    // Arrange
    const storage = memoryStorage();
    saveSettings(
      { aisolateUrl: "https://aisolate.example.com", airlockId: "hr-app-1", version: "pilot" },
      storage,
    );
    // Act
    const s = loadSettings(storage);
    // Assert
    expect(s).toEqual({
      aisolateUrl: "http://localhost:8080",
      airlockId: "hr-app-1",
      version: "pilot",
    });
  });

  it("givenSettingsStoredWithoutAVersion_whenLoaded_thenTheVersionIsUnset", () => {
    // Arrange
    const storage = memoryStorage();
    storage.setItem("aisolate.settings", JSON.stringify({ airlockId: "hr-app-1" }));
    // Act
    const s = loadSettings(storage);
    // Assert
    expect(s).toEqual({ aisolateUrl: "http://localhost:8080", airlockId: "hr-app-1", version: "" });
  });

  it("givenCorruptStoredValue_whenLoaded_thenIgnored", () => {
    // Arrange
    const storage = memoryStorage();
    storage.setItem("aisolate.settings", "{not json");
    // Act / Assert
    expect(loadSettings(storage).aisolateUrl).toBe("http://localhost:8080");
  });
});

describe("followLink", () => {
  const STORED = { aisolateUrl: "http://localhost:8080", airlockId: "clients", version: "v2" };
  const listing: AirlockListing[] = [
    {
      id: "clients",
      name: "Clients",
      description: "",
      versions: [{ version: "v2", description: "", endpoint: "", tools: [] }],
    },
    {
      id: "acme-hr",
      name: "HR",
      description: "",
      versions: [
        { version: "v1", description: "", endpoint: "", tools: [] },
        { version: "trial", description: "", endpoint: "", tools: [] },
      ],
    },
  ];

  it("given_airlock_and_version_in_the_query_when_settings_read_then_they_win_over_the_stored_ones", () => {
    // Arrange: the AIsolate UI's Try it on a draft links here with both, and the chat lists them
    const link = fromQuery("?airlock=acme-hr&version=trial");

    // Act
    const read = followLink(STORED, link, listing);

    // Assert
    expect(read).toEqual({
      settings: { ...STORED, airlockId: "acme-hr", version: "trial" },
      followed: true,
      notice: null,
    });
  });

  it("given_no_query_when_settings_read_then_the_stored_ones", () => {
    // Arrange
    const link = fromQuery("");

    // Act
    const read = followLink(STORED, link, listing);

    // Assert
    expect(read).toEqual({ settings: STORED, followed: false, notice: null });
  });

  it("given_the_links_version_not_listed_when_settings_read_then_the_stored_ones_and_why_not", () => {
    // Arrange: a draft that runs nothing, or whose testers do not hold the person signed in
    const link = fromQuery("?airlock=acme-hr&version=short");

    // Act
    const read = followLink(STORED, link, listing);

    // Assert: never another version of acme-hr in silence
    expect(read).toEqual({
      settings: STORED,
      followed: false,
      notice:
        "This link names version short of acme-hr, which you cannot ask: it is not running, or you are not one of its testers.",
    });
  });

  it("given_the_links_airlock_not_listed_when_settings_read_then_the_stored_ones_and_why_not", () => {
    // Arrange: an airlock that does not admit the person, or a name that is wrong
    const link = fromQuery("?airlock=payroll&version=trial");

    // Act
    const read = followLink(STORED, link, listing);

    // Assert
    expect(read).toEqual({
      settings: STORED,
      followed: false,
      notice:
        "This link names version trial of payroll, which you cannot ask: it is not running, or you are not one of its testers.",
    });
  });

  it.each([
    [
      "acme-hr",
      { settings: { ...STORED, airlockId: "acme-hr", version: "" }, followed: true, notice: null },
    ],
    [
      "payroll",
      {
        settings: STORED,
        followed: false,
        notice:
          "This link names payroll, which you cannot ask: it is not running, or it does not admit you.",
      },
    ],
  ])(
    "given_the_links_airlock_%s_alone_when_settings_read_then_its_newest_or_why_not",
    (airlock, expected) => {
      // Arrange
      const link = fromQuery(`?airlock=${airlock}`);

      // Act
      const read = followLink(STORED, link, listing);

      // Assert: "" is its newest, which the chat picks once it knows the versions
      expect(read).toEqual(expected);
    },
  );
  it.each([
    ["an_airlock_that_is_no_name", "?airlock=%3Cb%3Ecall%20us%3C%2Fb%3E&version=trial"],
    ["a_version_that_is_no_name", "?airlock=acme-hr&version=Call%20us%20now"],
    ["an_airlock_too_long_for_a_name", `?airlock=${"a".repeat(42)}`],
    ["a_version_too_long_for_a_name", `?airlock=acme-hr&version=${"v".repeat(32)}`],
  ])("given_a_link_naming_%s_when_settings_read_then_the_notice_repeats_nothing", (_, search) => {
    // Arrange: a link is anyone's to write; the notice shows only what has the shape of a name
    const link = fromQuery(search);

    // Act
    const read = followLink(STORED, link, listing);

    // Assert
    expect(read).toEqual({
      settings: STORED,
      followed: false,
      notice: "This link names no airlock or version this chat can ask.",
    });
  });
});

describe("keepLink and takeLink", () => {
  it("given_a_link_kept_before_the_sign_in_when_taken_after_it_then_the_link_once", () => {
    // Arrange: the sign-in's redirect comes back to / without the query
    const session = memoryStorage();
    keepLink("?airlock=acme-hr&version=trial", session);

    // Act
    const first = takeLink("", session);
    const second = takeLink("", session);

    // Assert
    expect(first).toEqual({ airlockId: "acme-hr", version: "trial" });
    expect(second).toEqual({});
  });

  it("given_a_link_in_the_address_when_taken_then_it_wins_over_one_kept", () => {
    // Arrange
    const session = memoryStorage();
    keepLink("?airlock=clients", session);

    // Act
    const taken = takeLink("?airlock=acme-hr&version=trial", session);

    // Assert
    expect(taken).toEqual({ airlockId: "acme-hr", version: "trial" });
    expect(session.length).toBe(0);
  });
});

describe("fromQuery", () => {
  it.each([
    ["?airlock=acme-hr&version=trial", { airlockId: "acme-hr", version: "trial" }],
    // Another airlock alone answers with its newest, not with a version named for the stored one.
    ["?airlock=acme-hr", { airlockId: "acme-hr", version: "" }],
    // A version names nothing without its airlock: a link is the AIsolate UI's, which names both.
    ["?version=trial", {}],
    ["?airlock=&version=", {}],
    ["?other=1", {}],
    ["", {}],
  ])("given_query_%s_when_read_then_%j", (search, expected) => {
    // Arrange / Act
    const asked = fromQuery(search);

    // Assert
    expect(asked).toEqual(expected);
  });
});

describe("pickAirlock", () => {
  const airlock = (id: string): AirlockListing => ({ id, name: id, description: "", versions: [] });
  const listing = [airlock("acme-hr"), airlock("hr-app-1")];

  it.each([
    {
      state: "ConfiguredAirlockStillListed",
      configured: "hr-app-1",
      available: listing,
      picked: "hr-app-1",
    },
    {
      state: "ConfiguredAirlockGoneAndOneOther",
      configured: "founders-finance",
      available: [airlock("hr-app-1")],
      picked: "hr-app-1",
    },
    {
      state: "ConfiguredAirlockGoneAndSeveralOthers",
      configured: "founders-finance",
      available: listing,
      picked: "",
    },
    {
      state: "ConfiguredAirlockGoneAndNoOther",
      configured: "founders-finance",
      available: [],
      picked: "",
    },
    { state: "NoneConfiguredAndSeveralAvailable", configured: "", available: listing, picked: "" },
  ])("given$state_whenPicked_then$picked", ({ configured, available, picked }) => {
    // Arrange / Act
    const chosen = pickAirlock(configured, available);
    // Assert
    expect(chosen).toBe(picked);
  });
});

describe("pickAirlockVersion", () => {
  const airlock = (id: string, ...versions: string[]): AirlockListing => ({
    id,
    name: id,
    description: "",
    versions: versions.map((version) => ({ version, description: "", endpoint: "", tools: [] })),
  });
  const listing = [airlock("acme-hr", "v9", "v10", "v2"), airlock("hr-app-1", "pilot")];

  it.each([
    {
      state: "ConfiguredVersionStillListed",
      configured: { airlockId: "acme-hr", version: "v2" },
      available: listing,
      picked: { airlockId: "acme-hr", version: "v2" },
    },
    {
      state: "ConfiguredVersionPulled",
      configured: { airlockId: "acme-hr", version: "v3" },
      available: listing,
      picked: { airlockId: "acme-hr", version: "v10" },
    },
    {
      state: "NoVersionConfigured",
      configured: { airlockId: "acme-hr", version: "" },
      available: listing,
      picked: { airlockId: "acme-hr", version: "v10" },
    },
    {
      state: "ConfiguredAirlockGoneAndOneOther",
      configured: { airlockId: "founders-finance", version: "v1" },
      available: [listing[1]],
      picked: { airlockId: "hr-app-1", version: "pilot" },
    },
    {
      state: "ConfiguredAirlockGoneAndSeveralOthers",
      configured: { airlockId: "founders-finance", version: "v1" },
      available: listing,
      picked: { airlockId: "", version: "" },
    },
    {
      state: "AirlockWithoutVersions",
      configured: { airlockId: "acme-hr", version: "v1" },
      available: [airlock("acme-hr")],
      picked: { airlockId: "acme-hr", version: "" },
    },
  ])("given$state_whenPicked_then$picked.version", ({ configured, available, picked }) => {
    // Arrange / Act
    const chosen = pickAirlockVersion(configured, available);
    // Assert
    expect(chosen).toEqual(picked);
  });
});
