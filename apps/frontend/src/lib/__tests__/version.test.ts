import { describe, expect, it } from "vitest";
import {
  type ConnectorDraft,
  afterSave,
  byVersionName,
  emptyVersionForm,
  endpointUrl,
  headerActionsOf,
  isConnector,
  isGateway,
  mainLlmOf,
  validateConnector,
  validateGateway,
  withConnector,
  withGateway,
} from "../version";
import { versionOf } from "./airlock.fixture";

describe("endpointUrl", () => {
  it.each([
    ["a whole URL", "https://ui.example/v1/x/chat", "https://ui.example/v1/x/chat"],
    ["a path on the API's host", "/v1/x/chat", "https://api.example/v1/x/chat"],
  ])("givenEndpoint_%s_whenEndpointUrl_thenTheFullUrl", (_, endpoint, expected) => {
    // Arrange
    const api = "https://api.example";

    // Act
    const url = endpointUrl(endpoint, api);

    // Assert
    expect(url).toBe(expected);
  });
});

describe("byVersionName", () => {
  it("givenNamesWithDigitRuns_whenSorted_thenDigitsCountByValue", () => {
    // Arrange
    const names = ["v10", "v2", "pilot", "v1"];

    // Act
    const sorted = [...names].sort(byVersionName);

    // Assert
    expect(sorted).toEqual(["pilot", "v1", "v2", "v10"]);
  });
});

describe("a gateway's form", () => {
  const draft = {
    name: "models",
    description: "OpenAI's client for our models",
    models: ["qwen", "granite"],
    on_behalf_of: ["reporting"],
  };

  it("givenANewGateway_whenItsFormIsMade_thenItsBlockAndNothingAChatVersionRuns", () => {
    // Arrange / Act
    const form = withGateway(emptyVersionForm(), draft);

    // Assert: the backend refuses a gateway with a model that answers, a prompt or tools
    expect(form).toEqual({
      ...emptyVersionForm(),
      version: "models",
      description: "OpenAI's client for our models",
      gateway: { models: ["qwen", "granite"], on_behalf_of: ["reporting"] },
    });
    expect(form.llm).toBe("");
    expect(form.prompt).toBe("");
  });

  it("givenAGatewaysDetailsEdited_whenItsFormIsMade_thenItsNewModelsAndClientsAndTheRestAsRead", () => {
    // Arrange
    const read = versionOf({
      form: {
        ...emptyVersionForm(),
        version: "models",
        description: "before",
        gateway: { models: ["qwen"], on_behalf_of: [] },
      },
    }).form;

    // Act
    const form = withGateway(read, { ...draft, description: "after" });

    // Assert
    expect(form).toEqual({
      ...read,
      description: "after",
      gateway: { models: ["qwen", "granite"], on_behalf_of: ["reporting"] },
    });
  });

  it.each([
    [[], ["gateway.models: name at least one model of the catalogue"]],
    [["qwen"], []],
  ])("givenTheModels_%j_whenChecked_thenTheBackendsWords", (models, problems) => {
    // Arrange / Act
    const found = validateGateway(models);

    // Assert
    expect(found).toEqual(problems);
  });

  it.each([
    ["AChatVersion", versionOf(), false, null],
    [
      "AGateway",
      versionOf({
        form: { ...emptyVersionForm(), gateway: { models: ["qwen", "granite"], on_behalf_of: [] } },
      }),
      true,
      "qwen, granite",
    ],
    [
      "AConnector",
      versionOf({
        endpoint: null,
        form: { ...emptyVersionForm(), connector: { tool_server: "archive" }, tools: ["x"] },
      }),
      false,
      "tool server archive",
    ],
  ])("given%s_whenRead_thenItsKindAndTheModelsItAnswersWith", (_, version, gateway, models) => {
    // Arrange / Act
    const kind = isGateway(version);
    const named = mainLlmOf(version);

    // Assert
    expect(kind).toBe(gateway);
    expect(named).toBe(models);
  });
});

describe("a connector's form", () => {
  const draft: ConnectorDraft = {
    name: "archive-v1",
    description: "The minutes' archive",
    tool_server: "archive",
    tools: ["search_minutes", "read_minute"],
  };

  it.each([
    ["alone", null],
    // A form with both blocks is a connector alone, as the backend reads it.
    ["beside_a_gateway_block", { models: ["qwen"], on_behalf_of: [] }],
  ])("given_a_connector_when_asked_then_it_is_one_and_no_gateway: %s", (_, gateway) => {
    // Arrange
    const version = versionOf({
      endpoint: null,
      form: {
        ...emptyVersionForm(),
        connector: { tool_server: "archive" },
        tools: ["search_minutes"],
        gateway,
      },
    });

    // Act
    const connector = isConnector(version);
    const gatewayToo = isGateway(version);

    // Assert
    expect(connector).toBe(true);
    expect(gatewayToo).toBe(false);
  });

  it.each([
    ["a_chat_version", versionOf()],
    [
      "a_gateway",
      versionOf({
        form: { ...emptyVersionForm(), gateway: { models: ["qwen"], on_behalf_of: [] } },
      }),
    ],
  ])("given_%s_when_asked_then_it_is_no_connector", (_, version) => {
    // Arrange / Act
    const connector = isConnector(version);

    // Assert
    expect(connector).toBe(false);
  });

  it("given_a_new_connector_when_its_form_is_made_then_its_block_name_description_and_tools_alone", () => {
    // Arrange / Act
    const form = withConnector(emptyVersionForm(), draft);

    // Assert: the backend refuses a connector with a model, a prompt, handlers or a gateway
    expect(form).toEqual({
      ...emptyVersionForm(),
      version: "archive-v1",
      description: "The minutes' archive",
      connector: { tool_server: "archive" },
      tools: ["search_minutes", "read_minute"],
    });
    expect(form.llm).toBe("");
    expect(form.prompt).toBe("");
    expect(form.gateway).toBeNull();
  });

  it("given_a_connectors_edit_when_its_form_is_made_then_its_new_block_and_tools_and_the_rest_as_read", () => {
    // Arrange
    const read = versionOf({
      endpoint: null,
      form: {
        ...emptyVersionForm(),
        version: "archive-v1",
        description: "before",
        connector: { tool_server: "minutes" },
        tools: ["search_minutes"],
      },
    }).form;

    // Act
    const form = withConnector(read, { ...draft, description: "after" });

    // Assert
    expect(form).toEqual({
      ...read,
      description: "after",
      connector: { tool_server: "archive" },
      tools: ["search_minutes", "read_minute"],
    });
  });

  it.each<[string, Partial<ConnectorDraft>, string[]]>([
    [
      "nothing",
      { tool_server: "", tools: [] },
      ["connector.toolServer is required", "tools: a connector lists at least one tool"],
    ],
    ["a_blank_tool_server", { tool_server: "  " }, ["connector.toolServer is required"]],
    ["no_tool", { tools: [] }, ["tools: a connector lists at least one tool"]],
    ["a_tool_server_and_a_tool", {}, []],
  ])("given_%s_when_checked_then_the_backends_words", (_, over, problems) => {
    // Arrange / Act
    const found = validateConnector({ ...draft, ...over });

    // Assert
    expect(found).toEqual(problems);
  });
});

describe("headerActionsOf", () => {
  const ENDPOINT = "/v1/x/chat";
  it.each([
    ["a_chat_version", versionOf({ endpoint: ENDPOINT }), true, true],
    ["a_chat_version_with_no_endpoint", versionOf({ endpoint: null }), true, false],
    [
      "a_connector_with_an_endpoint",
      versionOf({
        endpoint: ENDPOINT,
        form: { ...emptyVersionForm(), connector: { tool_server: "a" } },
      }),
      false,
      false,
    ],
    [
      "a_connector_with_no_endpoint",
      versionOf({
        endpoint: null,
        form: { ...emptyVersionForm(), connector: { tool_server: "a" } },
      }),
      false,
      false,
    ],
  ])("given_%s_when_header_actions_chosen_then_open_and_copy_follow", (_, v, open, copy) => {
    // Arrange / Act
    const actions = headerActionsOf(v);

    // Assert
    expect(actions).toEqual({ openForBuilding: open, copyEndpoint: copy });
  });
});

describe("afterSave", () => {
  const saved = versionOf({ revision: 2 });
  const reread = versionOf({ revision: 3 });
  it.each([
    ["a_connector_with_the_read_done", true, reread, reread],
    ["a_connector_with_the_read_failed", true, null, saved],
    ["a_chat_version", false, reread, saved],
  ])("given_%s_when_saved_then_the_page_shows_the_right_version", (_, connector, read, shown) => {
    // Arrange / Act
    const version = afterSave(saved, connector, read);

    // Assert
    expect(version).toBe(shown);
  });
});
