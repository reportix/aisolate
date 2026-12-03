import { describe, expect, it } from "vitest";
import {
  conversationsOf,
  validateDataSources,
  validateLlms,
  validateMainLlm,
  validateName,
  validateRetentionDays,
  validateVersion,
} from "../validate";
import type { DataSourceInput, Llm, LlmInput } from "../types";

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
    [false, "abc", []],
  ])("givenKeep_%j_andDays_%j_whenValidateRetentionDays_thenErrors_%j", (keep, days, expected) => {
    // Arrange: the table's checkbox and text

    // Act
    const errors = validateRetentionDays(keep, days);

    // Assert
    expect(errors).toEqual(expected);
  });
});

describe("conversationsOf", () => {
  it.each<[boolean, string, { keep: boolean; retention_days: number | null }]>([
    [false, "", { keep: false, retention_days: null }],
    [false, "30", { keep: false, retention_days: null }],
    [true, "", { keep: true, retention_days: null }],
    [true, "30", { keep: true, retention_days: 30 }],
    [true, " 7 ", { keep: true, retention_days: 7 }],
  ])("givenKeep_%j_andDays_%j_whenConversationsOf_thenSent_%j", (keep, days, expected) => {
    // Arrange: the table's checkbox and text

    // Act
    const sent = conversationsOf(keep, days);

    // Assert
    expect(sent).toStrictEqual(expected);
  });
});
