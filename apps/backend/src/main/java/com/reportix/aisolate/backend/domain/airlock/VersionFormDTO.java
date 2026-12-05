package com.reportix.aisolate.backend.domain.airlock;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.BorrowedTool;
import com.reportix.aisolate.config.Names;
import java.util.ArrayList;
import java.util.List;
import lombok.With;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * One airlock version as the developer fills it in, in the order an exchange runs: its name and
 * description; before the model, the context preparators and the memory handlers; the LLM that
 * answers, by id, with the prompt and the tools the model may call; after the model, the verifiers;
 * and its own LLMs, keyless, so no Bedrock model among them. Who may ask, and the data sources, are
 * its airlock's. A new version needs its name and its LLM. Tools and handlers are its code's,
 * listed by tool name and class simple name, and checked against the code by {@link
 * AirlockService}; a tool written {@code <airlock>/<tool>} is another airlock's, borrowed, kept as
 * written and never looked up in the code. Stored flat as the version's definition JSON, the name
 * and description in their own columns.
 *
 * <p>A version with a {@link Gateway} block is a gateway instead: callers send it their own
 * messages for the models it offers, so it names no model that answers, tells the model nothing and
 * runs no tool, handler or code. A chat version's block is null, and its stored definition has no
 * such key.
 */
@With
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record VersionFormDTO(
    String version,
    String description,
    List<String> contextPreparators,
    List<String> memoryHandlers,
    String llm,
    String prompt,
    List<String> tools,
    List<String> verifiers,
    List<LlmFormDTO> llms,
    // Named explicitly: isGateway() is ignored, and Jackson drops a property with an ignored
    // accessor unless another one names it.
    @JsonProperty("gateway") Gateway gateway) {

  /**
   * What makes a version a gateway, as the document's {@code gateway} block holds it.
   *
   * @param models ids from the catalogue its airlock sees, at least one, in the order its model
   *     list answers in; checked against the catalogue by {@link AirlockService}
   * @param onBehalfOf the machine clients that may name the person they ask for; none when absent
   */
  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  public record Gateway(List<String> models, List<String> onBehalfOf) {
    public Gateway {
      models = copy(models);
      onBehalfOf = copy(onBehalfOf);
    }
  }

  /** What a version tells the model when its developer wrote no prompt. */
  public static final String DEFAULT_PROMPT =
      "You are a governed assistant. Answer only from tool evidence and the documents provided to"
          + " you, and cite them as [ev-n]. When nothing answers, reply exactly: I don't know.";

  /**
   * Why a version's own Bedrock model is refused, after {@code llms[<i>].provider: }: its keys are
   * in a Secret, and a version names none. The deploy says it in the same words ({@code
   * DocumentForms}).
   */
  public static final String BEDROCK_REFUSED =
      "a version's model takes no credential, and a Bedrock model needs its access keys; define it"
          + " on its airlock";

  /**
   * Why a gateway is refused a handler list, after the list's field: it changes nothing on the way
   * to the model or back.
   */
  private static final String GATEWAY_HANDLER =
      "a gateway runs no handler; it relays what its callers send and what the model answers";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  public VersionFormDTO {
    // Unset strings read "" on the wire: the AIsolate UI relies on it.
    version = strip(version);
    description = strip(description);
    contextPreparators = copy(contextPreparators);
    memoryHandlers = copy(memoryHandlers);
    llm = strip(llm);
    prompt = prompt == null ? "" : prompt;
    tools = copy(tools);
    verifiers = copy(verifiers);
    // A Secret name is AIsolate's to give, and a version's models get none: no key comes with code.
    llms = LlmFormDTO.clean(llms).stream().map(row -> row.withSecretRef("")).toList();
  }

  /**
   * Whether it is a gateway rather than a chat version. Ignored by Jackson, which would otherwise
   * read it as a second, boolean {@code gateway} property.
   */
  @JsonIgnore
  public boolean isGateway() {
    return gateway != null;
  }

  /** The stored version, shaped as the form the AIsolate UI edits. */
  public static VersionFormDTO from(AirlockVersionRepository.Row row, JsonMapper json) {
    ObjectNode definition = ((ObjectNode) row.definition()).deepCopy();
    definition.put("version", row.version());
    definition.put("description", row.description());
    return json.treeToValue(definition, VersionFormDTO.class);
  }

  /**
   * The stored definition: the form without its name and description. A chat version's has no
   * {@code gateway} key, as before gateways.
   */
  public String toDefinitionJson(JsonMapper json) {
    ObjectNode definition = json.valueToTree(this);
    definition.remove(List.of("version", "description"));
    if (gateway == null) {
      definition.remove("gateway");
    }
    return json.writeValueAsString(definition);
  }

  /**
   * A chat version saved without a prompt tells the model {@link #DEFAULT_PROMPT}. A gateway tells
   * the model nothing: its callers send their own messages.
   */
  public VersionFormDTO withDefaultPrompt() {
    return isGateway() || !prompt.isBlank() ? this : withPrompt(DEFAULT_PROMPT);
  }

  /** One message per problem, each naming the field it is about, never its value. */
  public List<String> validate() {
    List<String> errors = new ArrayList<>(nameProblems(version));
    if (isGateway()) {
      errors.addAll(chatFieldsOfAGateway());
    } else {
      checkNames("context_preparators", contextPreparators, errors);
      checkNames("memory_handlers", memoryHandlers, errors);
      if (llm.isEmpty()) {
        errors.add("llm: name the model that answers, for example granite");
      }
      checkNames("tools", tools, errors);
      // A name with a slash is never the code's, so one that names no airlock's tool names nothing.
      BorrowedTool.problems(tools).forEach(problem -> errors.add("tools: " + problem));
      checkNames("verifiers", verifiers, errors);
    }
    errors.addAll(LlmFormDTO.validateKeyless(llms));
    for (int i = 0; i < llms.size(); i++) {
      LlmFormDTO row = llms.get(i);
      if (AirlockVersionDocument.BEDROCK.equals(row.provider())) {
        // With its keys or without: either way it cannot run from a version.
        errors.add("llms[" + i + "].provider: " + BEDROCK_REFUSED);
      } else if (row.bringsCredentials()) {
        errors.add(
            "llms["
                + i
                + "].api_key: a version's model takes no API key; define the model on its airlock");
      }
    }
    if (isGateway()) {
      if (gateway.models().isEmpty()) {
        errors.add("gateway.models: name at least one model of the catalogue");
      }
      Names.problems("model id", gateway.models())
          .forEach(problem -> errors.add("gateway.models: " + problem));
      // Matched against the token's client as the airlock's machine clients are.
      Names.clientProblems(gateway.onBehalfOf())
          .forEach(problem -> errors.add("gateway.on_behalf_of: " + problem));
    }
    return errors;
  }

  /**
   * One line for each field of a chat version a gateway holds, in the form's order: a version is a
   * chat version or a gateway, and the loader refuses a document that is both. Any prompt counts, a
   * blank one included, since the document would carry it.
   */
  private List<String> chatFieldsOfAGateway() {
    List<String> errors = new ArrayList<>();
    if (!contextPreparators.isEmpty()) {
      errors.add("context_preparators: " + GATEWAY_HANDLER);
    }
    if (!memoryHandlers.isEmpty()) {
      errors.add("memory_handlers: " + GATEWAY_HANDLER);
    }
    if (!llm.isEmpty()) {
      errors.add("llm: a gateway names no model that answers; it offers gateway.models");
    }
    if (!prompt.isEmpty()) {
      errors.add("prompt: a gateway tells the model nothing; its callers send their own messages");
    }
    if (!tools.isEmpty()) {
      errors.add("tools: a gateway runs no tool; its callers send their own");
    }
    if (!verifiers.isEmpty()) {
      errors.add("verifiers: " + GATEWAY_HANDLER);
    }
    return errors;
  }

  /**
   * What keeps {@code version} from naming a version, as a form says it: the one rule of a
   * version's name, a developer's or a built one's. Empty when nothing does.
   *
   * @param version stripped, as a form holds it
   */
  public static List<String> nameProblems(String version) {
    if (version.isEmpty()) {
      return List.of("version: required");
    }
    if (!Names.VERSION_LABEL.matcher(version).matches()) {
      return List.of("version: " + Names.VERSION_RULE);
    }
    if (version.equals("new")) {
      // The AIsolate UI's create page is .../versions/new.
      return List.of("version: new is reserved");
    }
    return List.of();
  }

  /** The form as the API returns it, so no credential reaches a log line through this record. */
  @Override
  public String toString() {
    return "VersionFormDTO" + JSON.writeValueAsString(this);
  }

  private static void checkNames(String field, List<String> names, List<String> errors) {
    Names.problems("name", names).forEach(problem -> errors.add(field + ": " + problem));
  }

  private static String strip(String s) {
    return s == null ? "" : s.strip();
  }

  private static List<String> copy(List<String> names) {
    return names == null ? List.of() : List.copyOf(names);
  }
}
