import { describe, expect, it } from "vitest";
import {
  validateDataSources,
  validateLlms,
  validateMainLlm,
  validateName,
  validateRetentionDays,
  validateToolServers,
  validateVersion,
} from "../validate";
import type { DataSourceInput, Llm, LlmInput, ToolServerInput } from "../types";

/** A row whose credentials a stored Secret holds, so a blank user and password keep it. */
const stored: DataSourceInput = {
  id: "acme_hr",
  url: "jdbc:postgresql://acme-db:5432/acme_hr",
  secret_ref: "hr-acme-ds-acme-hr-x7k2qa",
};

/** A new row: nothing stored yet. */
const typed: DataSourceInput = {
  id: "hr-documents",
  url: "jdbc:postgresql://acme-db:5432/acme_hr",
  secret_ref: "",
  username: "aisolate_context_preparator",
  password: "secret",
};

const granite: Llm = {
  id: "granite",
  provider: "ollama",
  url: "http://ollama:11434",
  model: "granite4.1:8b",
};

const nomic: Llm = { ...granite, id: "nomic", model: "nomic-embed-text" };

describe("validateName", () => {
  it.each<[string, string[]]>([
    ["Acme Financial Group", []],
    ["  ", ["name: required"]],
  ])("givenName_%j_whenValidateName_thenErrors_%j", (name, expected) => {
    // Arrange: the table's name

    // Act
    const errors = validateName(name);

    // Assert
    expect(errors).toEqual(expected);
  });
});

const bedrock: LlmInput = {
  id: "claude",
  provider: "bedrock",
  url: "https://bedrock-runtime.eu-central-1.amazonaws.com",
  model: "eu.anthropic.claude-haiku-5-5",
  secret_ref: "",
  access_key_id: "AKIAIOSFODNN7EXAMPLE",
  secret_access_key: "wJalrXUtnFEMI/K7MDENG",
};

describe("validateLlms", () => {
  it.each<[LlmInput[], string[]]>([
    // A Bedrock model: a URL that names a Region, and both keys or a stored Secret.
    [[bedrock], []],
    [[{ ...bedrock, access_key_id: "", secret_access_key: "", secret_ref: "s" }], []],
    [
      [{ ...bedrock, url: "https://models.example.com" }],
      [
        "llms[0].url: names no AWS Region: a Bedrock URL's host holds bedrock-runtime.<region>, as in https://bedrock-runtime.eu-central-1.amazonaws.com",
      ],
    ],
    [
      [{ ...bedrock, access_key_id: "", secret_access_key: " " }],
      ["llms[0].access_key_id: required", "llms[0].secret_access_key: required"],
    ],
    [
      [{ ...bedrock, secret_access_key: "", secret_ref: "s" }],
      ["llms[0].secret_access_key: required with access_key_id"],
    ],
    [
      [{ ...bedrock, access_key_id: "", secret_ref: "s" }],
      ["llms[0].access_key_id: required with secret_access_key"],
    ],
    [
      [{ ...bedrock, api_key: "sk-1" }],
      ["llms[0].api_key: a Bedrock model takes an access key, not an API key"],
    ],
    [
      [{ ...granite, access_key_id: "AKIA" }],
      ["llms[0].access_key_id: only a Bedrock model takes an access key"],
    ],
    // Row by row: any model, no type; an id once per level.
    [[granite, nomic], []],
    [[{ ...granite, id: " " }], ["llms[0].id: required"]],
    [[{ ...granite, id: "Granite 4" }], ["llms[0].id: lowercase letters, digits, _ or -"]],
    [[granite, { ...nomic, id: "granite" }], ["llms[1].id: granite is listed twice"]],
    [
      [{ id: "granite", provider: "", url: " ", model: "" }],
      ["llms[0].provider: required", "llms[0].url: required", "llms[0].model: required"],
    ],
  ])("givenRows_%#_whenValidateLlms_thenErrors", (rows, expected) => {
    // Arrange / Act
    const errors = validateLlms(rows);

    // Assert
    expect(errors).toEqual(expected);
  });
});

describe("validateDataSources", () => {
  it.each<[DataSourceInput[], string[]]>([
    // Row by row; a stored Secret keeps until a credential is typed.
    [[stored, typed], []],
    [[{ ...stored, id: " " }], ["data_sources[0].id: required"]],
    [[{ ...stored, id: "Acme HR" }], ["data_sources[0].id: lowercase letters, digits, _ or -"]],
    [[stored, { ...typed, id: "acme_hr" }], ["data_sources[1].id: acme_hr is listed twice"]],
    [[{ ...typed, username: "", password: "" }], ["data_sources[0].password: required with url"]],
    [[{ ...typed, username: " " }], ["data_sources[0].username: required with password"]],
    [[{ ...stored, username: "hr_reader" }], ["data_sources[0].password: required with url"]],
    [
      [{ id: "", url: "", secret_ref: "" }],
      ["data_sources[0].id: required", "data_sources[0].url: required"],
    ],
  ])("givenRows_%#_whenValidateDataSources_thenErrors", (rows, expected) => {
    // Arrange / Act
    const errors = validateDataSources(rows);

    // Assert
    expect(errors).toEqual(expected);
  });
});

describe("validateToolServers", () => {
  /** A row whose client's secret a stored Secret holds, so a blank secret keeps it. */
  const archive: ToolServerInput = {
    id: "archive",
    url: "https://archive.internal.example/mcp",
    audience: "archive-api",
    client_id: null,
    secret_ref: "acme-hr-ts-archive-k3x9pa",
  };
  /** A new row: nothing stored yet. */
  const fresh: ToolServerInput = { ...archive, id: "minutes", secret_ref: "" };
  const at = (url: string): ToolServerInput[] => [{ ...archive, url }];

  // The backend's sentences, the loader's for the fields and the API's for the credential, in its
  // order: every row's fields, then every row's secret.
  it.each<[string, ToolServerInput[], string[]]>([
    ["a_stored_row", [archive], []],
    ["http_inside_the_cluster", at("http://archive.records.svc:8080/mcp"), []],
    ["http_inside_the_cluster_by_its_full_name", at("http://archive.svc.cluster.local/mcp"), []],
    ["a_new_row_with_its_secret_typed", [{ ...fresh, client_secret: "typed" }], []],
    ["a_client_of_its_own", [{ ...archive, client_id: " aisolate " }], []],
    ["a_blank_client_id_for_aisolates_own", [{ ...archive, client_id: "  " }], []],
    ["no_id", [{ ...archive, id: " " }], ["toolServers[0].id is required"]],
    [
      "an_id_a_connector_cannot_name",
      [{ ...archive, id: "Archive" }],
      [
        "toolServers[0].id Archive: 1 to 41 lowercase letters, digits, _ or -, starting with a letter or digit",
      ],
    ],
    ["an_id_twice", [archive, { ...archive }], ["toolServers[1].id archive is listed twice"]],
    ["no_address", at(" "), ["toolServers[0].url is required"]],
    [
      "http_outside_the_cluster",
      at("http://archive.internal.example/mcp"),
      ["toolServers[0].url must be https, or http for a service inside the cluster"],
    ],
    [
      "no_scheme",
      at("archive.internal.example/mcp"),
      ["toolServers[0].url must be https, or http for a service inside the cluster"],
    ],
    [
      "a_user_in_the_address",
      at("https://reader@archive.internal.example/mcp"),
      ["toolServers[0].url must hold no user, no query and no fragment"],
    ],
    [
      "a_query_in_the_address",
      at("https://archive.internal.example/mcp?key=1"),
      ["toolServers[0].url must hold no user, no query and no fragment"],
    ],
    ["no_audience", [{ ...archive, audience: " " }], ["toolServers[0].audience is required"]],
    [
      "a_client_id_with_a_space",
      [{ ...archive, client_id: "aisolate client" }],
      [
        "toolServers[0].clientId must be a client id without spaces; leave it out for AIsolate's own",
      ],
    ],
    ["a_new_row_without_its_secret", [fresh], ["tool_servers[0].client_secret: required"]],
    [
      "a_new_row_with_a_blank_secret",
      [{ ...fresh, client_secret: "  " }],
      ["tool_servers[0].client_secret: required"],
    ],
    [
      "an_empty_row",
      [{ id: "", url: "", audience: "", client_id: null, secret_ref: "" }],
      [
        "toolServers[0].id is required",
        "toolServers[0].url is required",
        "toolServers[0].audience is required",
        "tool_servers[0].client_secret: required",
      ],
    ],
  ])("given_%s_when_validated_then_the_backends_sentences", (_, rows, expected) => {
    // Arrange / Act
    const errors = validateToolServers(rows);

    // Assert
    expect(errors).toEqual(expected);
  });
});

describe("validateVersion", () => {
  it.each<[string, string[]]>([
    ["v1", []],
    ["pilot-2026", []],
    [" ", ["name: required"]],
    ["V1", ["name: lowercase letters, digits and dashes"]],
    ["v1-", ["name: lowercase letters, digits and dashes"]],
    ["a".repeat(32), ["name: lowercase letters, digits and dashes"]],
    ["new", ["name: new is reserved"]],
  ])("givenName_%j_whenValidateVersion_thenErrors_%j", (name, expected) => {
    // Arrange: the table's name

    // Act
    const errors = validateVersion(name);

    // Assert
    expect(errors).toEqual(expected);
  });
});

describe("validateMainLlm", () => {
  it.each<[string, string[]]>([
    ["granite", []],
    [" ", ["llm: name the model that answers, for example granite"]],
  ])("givenLlm_%j_whenValidateMainLlm_thenErrors_%j", (id, expected) => {
    // Arrange: the table's id

    // Act
    const errors = validateMainLlm(id);

    // Assert
    expect(errors).toEqual(expected);
  });
});

describe("validateRetentionDays", () => {
  const PROBLEM = ["conversations.retention_days: a whole number, at least 1"];

  it.each<[boolean, string, string[]]>([
    [true, "", []],
    [true, "  ", []],
    [true, "1", []],
    [true, "30", []],
    [true, "0", PROBLEM],
    [true, "1.5", PROBLEM],
    [true, "abc", PROBLEM],
    [true, "-3", PROBLEM],
    [true, "030", PROBLEM],
    [true, "1e3", PROBLEM],
    [true, "123456789", []],
    [true, "1234567890", PROBLEM],
    [true, " 30 ", []],
    [false, "abc", []],
  ])("givenKeep_%j_andDays_%j_whenValidateRetentionDays_thenErrors_%j", (keep, days, expected) => {
    // Arrange: the table's checkbox and text

    // Act
    const errors = validateRetentionDays(keep, days);

    // Assert
    expect(errors).toEqual(expected);
  });
});
