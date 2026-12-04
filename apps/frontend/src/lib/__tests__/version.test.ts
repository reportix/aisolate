import { describe, expect, it } from "vitest";
import {
  byVersionName,
  emptyVersionForm,
  endpointUrl,
  isGateway,
  mainLlmOf,
  validateGateway,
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
  ])("given%s_whenRead_thenItsKindAndTheModelsItAnswersWith", (_, version, gateway, models) => {
    // Arrange / Act
    const kind = isGateway(version);
    const named = mainLlmOf(version);

    // Assert
    expect(kind).toBe(gateway);
    expect(named).toBe(models);
  });
});
