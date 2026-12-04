import type { AirlockListing } from "@/lib/api";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  followLink,
  fromQuery,
  keepLink,
  loadSettings,
  openChatVersion,
  pickAirlock,
  pickAirlockVersion,
  saveSettings,
  takeLink,
  withoutLink,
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
      conversations: false,
      versions: [{ version: "v2", description: "", endpoint: "", tools: [] }],
    },
    {
      id: "acme-hr",
      name: "HR",
      description: "",
      conversations: false,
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

  // The chat cannot tell why a version is not listed for the person: it does not run, its airlock
  // does not admit them (no role it lists, a builder at another provider than the chat's), or they
  // are none of its testers. One sentence true of all three, whichever it is.
  it.each([
    // a draft that runs nothing, or whose testers do not hold the person signed in
    [
      "a_version_its_airlock_lists_for_others",
      "?airlock=acme-hr&version=short",
      "short",
      "acme-hr",
    ],
    // an airlock that does not admit the person: their own draft's builder among them
    [
      "an_airlock_that_does_not_admit_the_person",
      "?airlock=payroll&version=trial",
      "trial",
      "payroll",
    ],
  ])(
    "given_the_links_version_of_%s_not_listed_when_settings_read_then_the_stored_ones_and_a_sentence_true_of_every_cause",
    (_, search, version, airlock) => {
      // Arrange
      const link = fromQuery(search);

      // Act
      const read = followLink(STORED, link, listing);

      // Assert: never another version in silence, and no cause named that may not be the one
      expect(read).toEqual({
        settings: STORED,
        followed: false,
        notice: `This link names version ${version} of ${airlock}, which you cannot ask: it is not running, its airlock does not admit you, or you are not one of its testers.`,
      });
    },
  );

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
  const airlock = (id: string): AirlockListing => ({
    id,
    name: id,
    description: "",
    conversations: false,
    versions: [],
  });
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
    conversations: false,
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

describe("openChatVersion", () => {
  const airlock = (...versions: string[]): AirlockListing => ({
    id: "acme-hr",
    name: "HR",
    description: "",
    conversations: false,
    versions: versions.map((version) => ({ version, description: "", endpoint: "", tools: [] })),
  });
  /** The open chat: a builder's Try it on their draft trial. */
  const CHAT = { airlockId: "acme-hr", version: "trial" };
  const GONE = {
    version: "trial",
    notice:
      "Version trial of HR is no longer available to you: it is not running, or you are not one of its testers. Choose another of its versions to go on.",
  };

  it("given_the_chats_version_still_listed_when_the_listing_is_read_again_then_it_and_no_notice", () => {
    // Arrange / Act
    const read = openChatVersion(CHAT, [airlock("v1", "trial")]);

    // Assert
    expect(read).toEqual({ version: "trial", notice: null });
  });

  // From the chat, each of these is the same thing: the listing it reads again, at the token's
  // renewal or any other, has no trial for the person any more.
  it.each([
    ["the_draft_stopped", airlock("v1")],
    ["the_draft_withdrawn", airlock("v1")],
    ["the_draft_made_invalid_by_a_deploy", airlock("v1", "v2")],
    ["the_person_taken_off_its_testers", airlock("v1")],
  ])(
    "given_%s_when_the_listing_is_read_again_then_the_chat_keeps_its_version_and_says_why",
    (_, after) => {
      // Arrange: the chat talked to trial while it was listed

      // Act
      const read = openChatVersion(CHAT, [after]);

      // Assert: never the airlock's newest in silence; the person chooses another
      expect(read).toEqual(GONE);
    },
  );

  it("given_a_chat_stored_without_a_version_when_read_then_its_airlocks_newest", () => {
    // Arrange: a chat kept from before an airlock had versions
    const chat = { airlockId: "acme-hr", version: "" };

    // Act
    const read = openChatVersion(chat, [airlock("v9", "v10")]);

    // Assert
    expect(read).toEqual({ version: "v10", notice: null });
  });

  it("given_the_chats_airlock_gone_when_read_then_no_version_notice", () => {
    // Arrange: the airlock's own notice says it, and its chats stay closed

    // Act
    const read = openChatVersion(CHAT, []);

    // Assert
    expect(read).toEqual({ version: "trial", notice: null });
  });
});

describe("withoutLink", () => {
  it.each([
    ["https://chat.example.com/?airlock=acme-hr&version=trial", "https://chat.example.com/"],
    // What else the address holds stays.
    [
      "https://chat.example.com/?lang=en&airlock=acme-hr&version=trial#top",
      "https://chat.example.com/?lang=en#top",
    ],
    ["https://chat.example.com/", "https://chat.example.com/"],
  ])("given_address_%s_when_the_link_was_taken_then_%s", (address, expected) => {
    // Arrange / Act: so that a reload does not take the link again and close the open chat
    const left = withoutLink(address);

    // Assert
    expect(left).toBe(expected);
  });
});
