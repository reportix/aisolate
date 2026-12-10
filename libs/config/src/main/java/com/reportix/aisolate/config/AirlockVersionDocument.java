package com.reportix.aisolate.config;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.math.BigInteger;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * One version of an airlock, what runs, in the order an exchange runs: what runs before the model,
 * the LLM that answers with its prompt and tools, what runs after, and the LLMs its code reads
 * beside its airlock's, its space's and the global ones. Who may ask, and the data sources, are its
 * airlock's: a data source needs a login, and a version holds no credential. A draft only narrows
 * who may ask, to its testers. Its name is {@code <airlock>-<version>}, unique across the install:
 * the backend refuses a version whose name another airlock's version already carries ({@code
 * hr-assistant} with {@code eu-v1} against {@code hr-assistant-eu} with {@code v1}). Handlers and
 * tools are listed by class simple name and tool name, and are its code's. A version with a {@link
 * Gateway} block is a gateway instead: callers send it their own messages for the models it names,
 * and it runs no prompt, tool, handler or code of its own. A version with a {@link Connector} block
 * is a connector: it offers the tools of one of its airlock's tool servers, to lend them, and has
 * no model, prompt, handler or code.
 */
public record AirlockVersionDocument(Metadata metadata, Spec spec) {

  public static final String OLLAMA = "ollama";

  /** A server that speaks OpenAI's chat completions and embeddings, with an optional API key. */
  public static final String OPENAI = "openai";

  /**
   * Amazon Bedrock, through its Converse API: its URL is the runtime endpoint, whose host names the
   * AWS Region ({@link BedrockModels#region}), and its access keys are in a Secret: the loader
   * refuses one without {@code secretRef} ({@link ConfigurationLoader}, the Python runtime's
   * likewise). The backend's version form and its deploy refuse a version's own one, so it is
   * defined on AIsolate, a space or an airlock; a hand-written AirlockVersion whose own one names a
   * Secret loads.
   */
  public static final String BEDROCK = "bedrock";

  /** The model providers the airlock pod has a client for, in the order messages list them. */
  public static final List<String> PROVIDERS = List.of(OLLAMA, OPENAI, BEDROCK);

  /** Why a provider is refused, or null; a blank one is the caller's to refuse as required. */
  public static String providerProblem(String provider) {
    return provider == null || provider.isBlank() || PROVIDERS.contains(provider)
        ? null
        : provider + " is not one of " + PROVIDERS;
  }

  /**
   * Version names in the AIsolate UI's order: a run of digits compares as a number, so {@code v2}
   * comes before {@code v10}, and the rest as text. Names equal as numbers, {@code v01} and {@code
   * v1}, fall back to text, so no two names tie.
   */
  public static final Comparator<String> VERSION_ORDER = AirlockVersionDocument::compareVersions;

  /**
   * @param airlock the Airlock it belongs to
   * @param version its label there, for example {@code v1}
   * @param llm the id of the LLM that answers, one of {@link Configuration#llmsOf}
   * @param tools the tools the model may call
   * @param llms its own LLMs, beside its airlock's, its space's and the global ones; none with a
   *     key, a version holds no credential
   * @param jar the code deployed to it; null for a version without code
   * @param draft its testers while it is a draft; null for a version that is none, and then left
   *     out of the document, so such a version's documents, and their revision, stay as they were
   * @param gateway the models a gateway serves; null for a chat version, and then left out of the
   *     document, so a chat version's documents, and their revision, stay as they were
   * @param connector the tool server a connector takes its tools from; null for any other version,
   *     and then left out of the document, so its documents, and their revision, stay as they were
   */
  public record Spec(
      String airlock,
      String version,
      String description,
      PreLlm preLLM,
      String llm,
      String prompt,
      List<String> tools,
      PostLlm postLLM,
      List<Llm> llms,
      Jar jar,
      Draft draft,
      Gateway gateway,
      Connector connector) {
    public Spec {
      tools = tools == null ? List.of() : List.copyOf(tools);
      llms = llms == null ? List.of() : List.copyOf(llms);
    }

    /** A version that is no connector. */
    public Spec(
        String airlock,
        String version,
        String description,
        PreLlm preLLM,
        String llm,
        String prompt,
        List<String> tools,
        PostLlm postLLM,
        List<Llm> llms,
        Jar jar,
        Draft draft,
        Gateway gateway) {
      this(
          airlock,
          version,
          description,
          preLLM,
          llm,
          prompt,
          tools,
          postLLM,
          llms,
          jar,
          draft,
          gateway,
          null);
    }

    /**
     * Its testers when it is a draft, none for a draft nobody can ask; null when it is no draft.
     * Whatever admits by a document reads the list here, so that a draft is never taken for a
     * version that is none.
     *
     * @throws IllegalStateException a draft without its list, which the loader refuses: read as
     *     null it would answer everyone its airlock admits
     */
    public List<String> draftTesters() {
      if (draft == null) {
        return null;
      }
      if (draft.testers() == null) {
        throw new IllegalStateException(
            airlock + "/" + version + ": spec.draft.testers is required");
      }
      return draft.testers();
    }
  }

  /**
   * What makes a version a draft: of those its airlock admits, only its testers may ask it.
   *
   * @param testers their e-mails, compared with the letters A to Z lower-cased and nothing else
   *     folded; none is a draft nobody can ask. Null only in a document the loader refuses.
   */
  public record Draft(List<String> testers) {
    public Draft {
      // A missing list stays null, unlike the other lists: read as an empty one it would load, and
      // the loader could no longer tell a draft written without its testers from one meant to
      // have none.
      testers = testers == null ? null : List.copyOf(testers);
    }
  }

  /**
   * What makes a version a gateway: callers send it OpenAI's chat completions for the models it
   * names, and the person it answers comes from the token. Who may call stays its airlock's.
   *
   * @param models ids from the catalogue its airlock sees ({@link Configuration#llmsOf}), at least
   *     one, as written and in their order, the order its model list answers in
   * @param onBehalfOf the machine clients, by {@code azp}, that may name the person they ask for;
   *     none when absent
   */
  public record Gateway(List<String> models, List<String> onBehalfOf) {
    public Gateway {
      models = models == null ? List.of() : List.copyOf(models);
      onBehalfOf = onBehalfOf == null ? List.of() : List.copyOf(onBehalfOf);
    }
  }

  /**
   * What makes a version a connector: the tools it lists are those of one of its airlock's tool
   * servers, by the server's names, which it lends as any lending version lends its own. Who may
   * reach them stays its airlock's.
   *
   * @param toolServer the id of one of its airlock's tool servers ({@link
   *     AirlockDocument#toolServer})
   */
  public record Connector(String toolServer) {}

  /** Before the model sees the question: what shapes it, and what it reads. */
  public record PreLlm(
      ContextPreparator contextPreparator, ConversationMemory conversationMemory) {}

  public record ContextPreparator(List<String> handlers) {
    public ContextPreparator {
      handlers = handlers == null ? List.of() : List.copyOf(handlers);
    }
  }

  public record ConversationMemory(List<String> handlers) {
    public ConversationMemory {
      handlers = handlers == null ? List.of() : List.copyOf(handlers);
    }
  }

  /** After the model answered: what judges the answer. */
  public record PostLlm(AnswerVerifier answerVerifier) {}

  public record AnswerVerifier(List<String> handlers) {
    public AnswerVerifier {
      handlers = handlers == null ? List.of() : List.copyOf(handlers);
    }
  }

  /**
   * The code deployed to a version, as the cluster's documents carry it: the artifact's {@code
   * sha256:<hex>}, each loading pod's check that it runs what was deployed, the tools it publishes,
   * and its language, which picks the pods' images.
   *
   * @param language {@link #PYTHON} for a Python artifact; null or {@link #JAVA} for a jar. Left
   *     null for a jar, so a Java version's documents, and their revision, stay as they were.
   */
  public record Jar(String digest, List<String> tools, String language) {

    public static final String JAVA = "java";
    public static final String PYTHON = "python";

    public Jar {
      tools = tools == null ? List.of() : List.copyOf(tools);
    }

    public boolean python() {
      return PYTHON.equals(language);
    }
  }

  public String name() {
    return metadata.name();
  }

  /** The tools the model may call, as {@code spec.tools} writes them: its own and borrowed ones. */
  public List<String> tools() {
    return spec.tools();
  }

  /**
   * The tools of its own code: {@code spec.tools} without the names that hold a {@code /}, in
   * order. What a pod serves as its version's tools reads these alone, so a borrowed name never
   * becomes a tool of the pod that lists it.
   */
  public List<String> ownTools() {
    return spec.tools().stream().filter(name -> !BorrowedTool.isBorrowed(name)).toList();
  }

  /**
   * The tools other airlocks lend it, in order: the names of {@code spec.tools} that {@link
   * BorrowedTool#parse} takes.
   */
  public List<BorrowedTool> borrowedTools() {
    return spec.tools().stream().map(BorrowedTool::parse).filter(Objects::nonNull).toList();
  }

  public boolean hasCode() {
    return spec.jar() != null;
  }

  /**
   * Whether it is a gateway rather than a chat version. Ignored by Jackson, which would otherwise
   * read the getter as a {@code gateway} property of the document beside {@code spec.gateway}.
   */
  @JsonIgnore
  public boolean isGateway() {
    return spec.gateway() != null;
  }

  /**
   * Whether it is a connector: the block is there, empty included, which the loader refuses.
   * Ignored by Jackson for the reason {@link #isGateway} is.
   */
  @JsonIgnore
  public boolean isConnector() {
    return spec.connector() != null;
  }

  /** Whether it is a chat version: neither a gateway nor a connector. */
  @JsonIgnore
  public boolean isChat() {
    return !isGateway() && !isConnector();
  }

  public List<String> contextPreparatorHandlers() {
    return spec.preLLM() == null || spec.preLLM().contextPreparator() == null
        ? List.of()
        : spec.preLLM().contextPreparator().handlers();
  }

  public List<String> memoryHandlers() {
    return spec.preLLM() == null || spec.preLLM().conversationMemory() == null
        ? List.of()
        : spec.preLLM().conversationMemory().handlers();
  }

  public List<String> verifierHandlers() {
    return spec.postLLM() == null || spec.postLLM().answerVerifier() == null
        ? List.of()
        : spec.postLLM().answerVerifier().handlers();
  }

  private static int compareVersions(String a, String b) {
    int i = 0;
    int j = 0;
    while (i < a.length() && j < b.length()) {
      if (Character.isDigit(a.charAt(i)) && Character.isDigit(b.charAt(j))) {
        int endA = endOfDigits(a, i);
        int endB = endOfDigits(b, j);
        int byValue =
            new BigInteger(a.substring(i, endA)).compareTo(new BigInteger(b.substring(j, endB)));
        if (byValue != 0) {
          return byValue;
        }
        i = endA;
        j = endB;
      } else if (a.charAt(i) != b.charAt(j)) {
        return Character.compare(a.charAt(i), b.charAt(j));
      } else {
        i++;
        j++;
      }
    }
    int byLength = Integer.compare(a.length() - i, b.length() - j);
    return byLength != 0 ? byLength : a.compareTo(b);
  }

  private static int endOfDigits(String name, int from) {
    int end = from;
    while (end < name.length() && Character.isDigit(name.charAt(end))) {
      end++;
    }
    return end;
  }
}
