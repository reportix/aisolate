import { afterEach, describe, expect, it, vi } from "vitest";
import { ConfigError, configReader, configResponse, failStartOn, notSet } from "../runtime-config";

const ALLOW = "X_ALLOW_HTTP";

/** The error a read throws, so a test can look at more than its type. */
function refusal(read: () => unknown): ConfigError {
  try {
    read();
  } catch (e) {
    if (e instanceof ConfigError) return e;
    throw e;
  }
  throw new Error("the read was not refused");
}

describe("configReader", () => {
  // The brief's rule texts, verbatim: the pod's log is all an installer sees.
  const HOST = "must be a URL with a host";
  const HTTPS = "must be an https: URL (http: needs X_ALLOW_HTTP=true)";
  const USER = "must not carry a user or a password";
  const QUERY = "must not carry a query or a fragment";

  it.each<[string, { base?: boolean }, string]>([
    ["not a url", {}, HOST],
    ["https://", {}, HOST],
    ["ftp://x.example.com", {}, HTTPS],
    ["javascript:alert(1)", {}, HOST],
    // A host, so only the scheme rule keeps it out of a link.
    ["javascript://x.example.com/%0Aalert(1)", {}, HTTPS],
    ["http://x.example.com", {}, HTTPS],
    ["https://user:hunter2@x.example.com", {}, USER],
    ["https://x.example.com/?q=1", { base: true }, QUERY],
    ["https://x.example.com/#f", { base: true }, QUERY],
  ])(
    "givenAMalformedUrl_whenRead_thenRefusedNamingTheVariableNotTheValue: %s",
    (value, opts, rule) => {
      // Arrange
      const reader = configReader({ X_URL: value }, ALLOW);
      // Act
      const read = () => reader.url("X_URL", opts);
      // Assert
      expect(read).toThrow(ConfigError);
      const error = refusal(read);
      expect(error.variable).toBe("X_URL");
      expect(error.message).toBe(`X_URL ${rule}`);
      for (const secret of ["hunter2", "x.example.com", "alert"]) {
        expect(error.message).not.toContain(secret);
      }
    },
  );

  it("givenHttpAndTheFlagFalse_whenRead_thenRefused", () => {
    // Arrange
    const reader = configReader({ X_URL: "http://localhost:8080", X_ALLOW_HTTP: "false" }, ALLOW);
    // Act
    const read = () => reader.url("X_URL", { base: true });
    // Assert
    expect(read).toThrow(`X_URL ${HTTPS}`);
  });

  it("givenAMalformedAllowFlag_whenTheReaderIsCreated_thenRefusedNamingTheFlag", () => {
    // Arrange / Act
    const error = refusal(() => configReader({ X_ALLOW_HTTP: "yes" }, ALLOW));
    // Assert
    expect(error.variable).toBe("X_ALLOW_HTTP");
    expect(error.message).toBe("X_ALLOW_HTTP must be true or false");
  });

  it("givenHttpAllowed_whenRead_thenHttpAccepted", () => {
    // Arrange
    const reader = configReader({ X_URL: "http://localhost:8080", X_ALLOW_HTTP: "TRUE" }, ALLOW);
    // Act
    const url = reader.url("X_URL", { base: true });
    // Assert
    expect(url).toBe("http://localhost:8080");
  });

  it("givenSpacesAndATrailingSlash_whenReadAsBase_thenTrimmed", () => {
    // Arrange
    const reader = configReader({ X_URL: " https://API.example.com/ \n" }, ALLOW);
    // Act
    const url = reader.url("X_URL", { base: true });
    // Assert
    expect(url).toBe("https://api.example.com");
  });

  it("givenAPathAndAPort_whenReadAsBase_thenKept", () => {
    // Arrange
    const reader = configReader({ X_URL: "https://example.com:8443/aisolate/" }, ALLOW);
    // Act
    const url = reader.url("X_URL", { base: true });
    // Assert
    expect(url).toBe("https://example.com:8443/aisolate");
  });

  it.each([
    "https://jaeger.example.com/trace/{trace_id}",
    "https://jaeger.example.com/search?traceID={trace_id}",
  ])("givenATraceTemplate_whenRead_thenThePlaceholderIsKeptLiterally: %s", (template) => {
    // Arrange
    const reader = configReader({ X_URL: template }, ALLOW);
    // Act
    const url = reader.url("X_URL", { placeholder: "{trace_id}" });
    // Assert
    expect(url).toBe(template);
  });

  it("givenATraceTemplateWithoutSlashes_whenRead_thenTheLinkABrowserFollows", () => {
    // Arrange
    const reader = configReader({ X_URL: "https:jaeger.example.com/trace/{trace_id}" }, ALLOW);
    // Act
    const url = reader.url("X_URL", { placeholder: "{trace_id}" });
    // Assert
    expect(url).toBe("https://jaeger.example.com/trace/{trace_id}");
  });

  it.each([
    "https://jaeger.example.com/trace/",
    // In the text, but the parsed link drops it: the link served would be /trace/.
    "https://jaeger.example.com/trace/{trace_id}/..",
  ])("givenATraceUrlWithoutThePlaceholder_whenRead_thenRefused: %s", (template) => {
    // Arrange
    const reader = configReader({ X_URL: template }, ALLOW);
    // Act
    const read = () => reader.url("X_URL", { placeholder: "{trace_id}" });
    // Assert
    expect(read).toThrow("X_URL must contain {trace_id}");
  });

  it.each<[string, string | undefined]>([
    ["Empty", ""],
    ["Spaces", "  "],
    ["Absent", undefined],
  ])("givenABlankVariable_whenRead_thenNull: %s", (_, value) => {
    // Arrange
    const reader = configReader({ X_URL: value }, ALLOW);
    // Act / Assert
    expect(reader.url("X_URL")).toBeNull();
    expect(reader.text("X_URL")).toBeNull();
  });

  it("givenText_whenRead_thenTrimmed", () => {
    // Arrange
    const reader = configReader({ X_TEXT: "  aisolate-ui \n" }, ALLOW);
    // Act / Assert
    expect(reader.text("X_TEXT")).toBe("aisolate-ui");
  });

  it.each<[string | undefined, boolean]>([
    ["true", true],
    ["False", false],
    [undefined, false],
  ])("givenAFlag_whenRead_thenOnlyTrueOrFalse: %s", (value, expected) => {
    // Arrange
    const reader = configReader({ X_FLAG: value }, ALLOW);
    // Act / Assert
    expect(reader.flag("X_FLAG")).toBe(expected);
  });

  it("givenAFlagThatIsNeitherTrueNorFalse_whenRead_thenRefused", () => {
    // Arrange
    const reader = configReader({ X_FLAG: "yes" }, ALLOW);
    // Act
    const read = () => reader.flag("X_FLAG");
    // Assert
    expect(read).toThrow("X_FLAG must be true or false");
  });
});

describe("notSet", () => {
  it("givenNotSet_whenThrown_thenTheBuildArgumentIsNamed", () => {
    // Arrange / Act
    const error = refusal(() => notSet("X_URL", "NEXT_PUBLIC_X"));
    // Assert
    expect(error.variable).toBe("X_URL");
    expect(error.message).toBe("X_URL is not set (it replaces the build argument NEXT_PUBLIC_X)");
  });
});

describe("configResponse", () => {
  it("givenValues_whenAnswered_thenJsonAndNoStore", async () => {
    // Arrange / Act
    const res = configResponse({ a: 1 });
    // Assert
    expect(res.headers.get("Cache-Control")).toBe("no-store");
    expect(await res.text()).toBe('{"a":1}');
  });
});

describe("failStartOn", () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  function spies() {
    const exit = vi.spyOn(process, "exit").mockImplementation((() => undefined) as never);
    const error = vi.spyOn(console, "error").mockImplementation(() => undefined);
    return { exit, error };
  }

  it("givenAConfigError_whenTheServerStarts_thenItLogsTheMessageAndExits1", () => {
    // Arrange
    const { exit, error } = spies();
    // Act
    failStartOn(() => {
      throw new ConfigError("X_URL", "must be a URL with a host");
    });
    // Assert
    expect(error).toHaveBeenCalledWith("AIsolate: X_URL must be a URL with a host");
    expect(exit).toHaveBeenCalledWith(1);
  });

  it("givenAnotherError_whenTheServerStarts_thenItLogsNoDetailAndExits1", () => {
    // Arrange
    const { exit, error } = spies();
    // Act
    failStartOn(() => {
      throw new TypeError("https://user:hunter2@x.example.com");
    });
    // Assert
    expect(error).toHaveBeenCalledWith("AIsolate: the configuration could not be read");
    expect(error).toHaveBeenCalledTimes(1);
    expect(exit).toHaveBeenCalledWith(1);
  });

  it("givenNoError_whenTheServerStarts_thenItNeitherLogsNorExits", () => {
    // Arrange
    const { exit, error } = spies();
    // Act
    failStartOn(() => ({ a: 1 }));
    // Assert
    expect(error).not.toHaveBeenCalled();
    expect(exit).not.toHaveBeenCalled();
  });
});
