package com.reportix.aisolate.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.MappingIterator;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.dataformat.yaml.YAMLMapper;
import tools.jackson.dataformat.yaml.YAMLWriteFeature;

/**
 * Reads a directory of {@code aisolate.dev/v1} documents into one {@link Configuration}. Every
 * problem is collected and reported at once, each naming its file, document and field, so {@code
 * aisolate validate} shows the whole picture. Unknown fields are problems: a typo must fail here,
 * not silently do nothing later.
 */
public final class ConfigurationLoader {

  public static final String GROUP = "aisolate.dev";
  public static final String API_VERSION = GROUP + "/v1";

  // Map keys sorted on the way out: a resource read back from a Kubernetes API server carries its
  // keys sorted, and the canonical form (the revision) must not depend on who serialised it.
  private static final YAMLMapper YAML =
      YAMLMapper.builder()
          .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
          // A key written twice would otherwise load its last value, silently.
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(YAMLWriteFeature.MINIMIZE_QUOTES)
          .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
          .changeDefaultPropertyInclusion(
              inclusion -> inclusion.withValueInclusion(JsonInclude.Include.NON_NULL))
          .build();

  private ConfigurationLoader() {}

  /** Every {@code .yaml} or {@code .yml} file in the directory, in name order. */
  public static Configuration load(Path directory) {
    Map<String, String> files = new LinkedHashMap<>();
    try (Stream<Path> list = Files.list(directory)) {
      for (Path file : list.sorted().toList()) {
        String name = file.getFileName().toString();
        if (name.endsWith(".yaml") || name.endsWith(".yml")) {
          files.put(name, Files.readString(file, StandardCharsets.UTF_8));
        }
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return parse(files);
  }

  /**
   * The documents a pod serves, as the controller renders its env: the mounted directory, and the
   * revision computed for it, which must be the one the files hash to (blank: theirs).
   *
   * @throws IllegalStateException no directory
   */
  public static Configuration load(String dir, String revision) {
    if (dir == null || dir.isBlank()) {
      throw new IllegalStateException(
          "AISOLATE_CONFIG_DIR is required: the directory of the release's documents");
    }
    return load(Path.of(dir)).declaredAs(revision);
  }

  /** Files by name; the revision is computed over them in this order. */
  public static Configuration parse(Map<String, String> filesByName) {
    Documents documents = new Documents();
    for (Map.Entry<String, String> file : filesByName.entrySet()) {
      try (MappingIterator<JsonNode> stream =
          YAML.readerFor(JsonNode.class).readValues(file.getValue())) {
        while (stream.hasNext()) {
          JsonNode node = stream.next();
          if (node != null && node.isObject()) {
            documents.read(file.getKey(), node);
          }
        }
      } catch (RuntimeException unreadable) {
        documents.problems.add(file.getKey() + ": " + firstLine(unreadable.getMessage()));
      }
    }
    if (documents.count == 0 && documents.problems.isEmpty()) {
      documents.problems.add("no documents: expected .yaml files with apiVersion " + API_VERSION);
    }
    documents.validateReferences();
    if (!documents.problems.isEmpty()) {
      throw new ConfigurationException(documents.problems);
    }
    GlobalDocument global = documents.global();
    return new Configuration(
        revision(global, documents.spaces, documents.airlocks, documents.airlockVersions),
        global,
        documents.spaces,
        documents.airlocks,
        documents.airlockVersions);
  }

  /** YAML, one document per object, {@code ---} between them. */
  public static String toYaml(List<?> documents) {
    StringBuilder out = new StringBuilder();
    for (Object document : documents) {
      out.append(canonical(document));
    }
    return out.toString();
  }

  /**
   * One document, {@code ---} first: the same bytes whoever serialised it (file, backend,
   * Kubernetes API server), so the revision is a name every side agrees on.
   */
  public static String canonical(Object document) {
    JsonNode node = YAML.valueToTree(document);
    // The records carry the name in metadata; apiVersion and kind are ours to add.
    ObjectNode framed = YAML.createObjectNode();
    framed.put("apiVersion", API_VERSION);
    framed.put("kind", kind(document));
    framed.set("metadata", node.get("metadata"));
    framed.set("spec", node.get("spec"));
    String yaml = YAML.writeValueAsString(framed);
    yaml = yaml.startsWith("---") ? yaml : "---\n" + yaml;
    return yaml.endsWith("\n") ? yaml : yaml + "\n";
  }

  /** The file a document travels in to a pod: {@code <Kind>-<name>.yaml}. */
  public static String fileName(Object document) {
    return kind(document) + "-" + name(document) + ".yaml";
  }

  /**
   * The Kubernetes kind of a document record: {@code Global}, {@code Space}, {@code Airlock},
   * {@code AirlockVersion}.
   */
  public static String kind(Object document) {
    return document.getClass().getSimpleName().replace("Document", "");
  }

  /**
   * First twelve hex digits of SHA-256 over every document in canonical form, sorted by kind and
   * name: formatting, file names and key order do not matter, any value does. A missing Global
   * counts as the empty one it reads as.
   */
  static String revision(
      GlobalDocument global,
      Map<String, SpaceDocument> spaces,
      Map<String, AirlockDocument> airlocks,
      Map<String, AirlockVersionDocument> airlockVersions) {
    try {
      MessageDigest sha = MessageDigest.getInstance("SHA-256");
      List<Object> all = new ArrayList<>();
      all.add(global);
      all.addAll(spaces.values());
      all.addAll(airlocks.values());
      all.addAll(airlockVersions.values());
      all.sort(
          Comparator.comparing(ConfigurationLoader::kind).thenComparing(ConfigurationLoader::name));
      for (Object document : all) {
        sha.update((kind(document) + "/" + name(document)).getBytes(StandardCharsets.UTF_8));
        sha.update((byte) 0);
        sha.update(canonical(document).getBytes(StandardCharsets.UTF_8));
      }
      return HexFormat.of().formatHex(sha.digest()).substring(0, 12);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String name(Object document) {
    return switch (document) {
      case GlobalDocument g -> g.name();
      case SpaceDocument s -> s.name();
      case AirlockDocument a -> a.name();
      case AirlockVersionDocument v -> v.name();
      default -> throw new IllegalArgumentException("not a document: " + document.getClass());
    };
  }

  private static boolean blank(String s) {
    return s == null || s.isBlank();
  }

  /** A parser's message without its trace of the input: its first line. */
  public static String firstLine(String message) {
    return message == null ? "invalid" : message.lines().findFirst().orElse("invalid");
  }

  /** The documents of one parse, with the file each came from and the problems found so far. */
  private static final class Documents {
    final Map<String, GlobalDocument> globals = new LinkedHashMap<>();
    final Map<String, SpaceDocument> spaces = new LinkedHashMap<>();
    final Map<String, AirlockDocument> airlocks = new LinkedHashMap<>();
    final Map<String, AirlockVersionDocument> airlockVersions = new LinkedHashMap<>();
    final Map<String, String> fileOf = new LinkedHashMap<>();
    final List<String> problems = new ArrayList<>();
    int count;

    GlobalDocument global() {
      return globals.getOrDefault(GlobalDocument.NAME, GlobalDocument.empty());
    }

    void read(String file, JsonNode node) {
      String apiVersion = node.path("apiVersion").asString(null);
      // A release may hold other objects (Secrets, say): another API group is not ours.
      if (!blank(apiVersion) && !apiVersion.startsWith(GROUP + "/")) {
        return;
      }
      count++;
      String kind = node.path("kind").asString("");
      // path(), not get(): a missing metadata reads as a blank name, a problem like any other.
      String name = node.path("metadata").path("name").asString("");
      String where = file + ": " + (kind + " " + name).strip();
      if (!API_VERSION.equals(apiVersion)) {
        problems.add(where + ": apiVersion " + apiVersion + " is not " + API_VERSION);
        return;
      }
      // A version's name is <airlock>-<version>, checked against both once they are read.
      if ("AirlockVersion".equals(kind) && blank(name)) {
        problems.add(where + ": metadata.name is required");
        return;
      }
      if (!"AirlockVersion".equals(kind) && !Names.SLUG.matcher(name).matches()) {
        problems.add(where + ": metadata.name '" + name + "': " + Names.SLUG_RULE);
        return;
      }
      // The frame (apiVersion, kind) is ours; the records carry metadata and spec only.
      ObjectNode body = ((ObjectNode) node).deepCopy();
      body.remove("apiVersion");
      body.remove("kind");
      // A draft key with nothing under it is a draft written without its testers, refused with the
      // other broken drafts: read as null it would be a version that is no draft, open to everyone
      // its airlock admits.
      if ("AirlockVersion".equals(kind) && body.path("spec").path("draft").isNull()) {
        ((ObjectNode) body.get("spec")).putObject("draft");
      }
      // The key makes the gateway likewise: with nothing under it, it is a gateway written without
      // its models, refused as such, never read past as a chat version.
      if ("AirlockVersion".equals(kind) && body.path("spec").path("gateway").isNull()) {
        ((ObjectNode) body.get("spec")).putObject("gateway");
      }
      try {
        switch (kind) {
          case "Global" ->
              put(globals, YAML.treeToValue(body, GlobalDocument.class), name, file, where);
          case "Space" ->
              put(spaces, YAML.treeToValue(body, SpaceDocument.class), name, file, where);
          case "Airlock" ->
              put(airlocks, YAML.treeToValue(body, AirlockDocument.class), name, file, where);
          case "AirlockVersion" ->
              put(
                  airlockVersions,
                  YAML.treeToValue(body, AirlockVersionDocument.class),
                  name,
                  file,
                  where);
          default -> problems.add(where + ": unknown kind " + kind);
        }
      } catch (RuntimeException invalid) {
        problems.add(where + ": " + firstLine(invalid.getMessage()));
      }
    }

    private <T> void put(Map<String, T> into, T document, String name, String file, String where) {
      String key = document.getClass().getSimpleName() + "/" + name;
      if (into.containsKey(name)) {
        problems.add(where + ": already defined in " + fileOf.get(key));
        return;
      }
      into.put(name, document);
      fileOf.put(key, file);
    }

    private String where(Object document, String kind, String name) {
      return fileOf.get(document.getClass().getSimpleName() + "/" + name)
          + ": "
          + kind
          + " "
          + name;
    }

    void validateReferences() {
      for (GlobalDocument global : globals.values()) {
        String where = where(global, "Global", global.name());
        // Any other name is a second Global: the install has one.
        if (!GlobalDocument.NAME.equals(global.name())) {
          problems.add(where + ": metadata.name must be " + GlobalDocument.NAME);
        }
        validateLlms(global.spec().llms(), where + ": spec.llms");
        validateDataSources(global.spec().dataSources(), where + ": spec.dataSources");
      }
      for (SpaceDocument space : spaces.values()) {
        String where = where(space, "Space", space.name());
        SpaceDocument.Spec spec = space.spec();
        if (spec == null) {
          problems.add(where + ": spec is required");
          continue;
        }
        validateRoleNames(spec.access() == null ? List.of() : spec.access().roles(), where);
        validateLlms(spec.llms(), where + ": spec.llms");
        validateDataSources(spec.dataSources(), where + ": spec.dataSources");
      }
      for (AirlockDocument airlock : airlocks.values()) {
        String where = where(airlock, "Airlock", airlock.name());
        AirlockDocument.Spec spec = airlock.spec();
        if (spec == null) {
          problems.add(where + ": spec is required");
          continue;
        }
        if (blank(spec.space())) {
          problems.add(where + ": spec.space is required");
        } else if (!spaces.containsKey(spec.space())) {
          problems.add(where + ": spec.space " + spec.space() + " is no Space");
        }
        validateAirlockAccess(spec.access(), where);
        validateConversations(spec.conversations(), where);
        validateLending(airlock, where);
        validateLlms(spec.llms(), where + ": spec.llms");
        validateDataSources(spec.dataSources(), where + ": spec.dataSources");
      }
      for (AirlockVersionDocument version : airlockVersions.values()) {
        String where = where(version, "AirlockVersion", version.name());
        if (version.spec() == null) {
          problems.add(where + ": spec is required");
          continue;
        }
        AirlockDocument airlock = validateIdentity(version, where);
        validateVersion(version, where);
        SpaceDocument space =
            airlock == null || airlock.spec() == null ? null : spaces.get(airlock.spec().space());
        boolean catalogue = space != null && space.spec() != null;
        // A gateway runs no code and has no main LLM: its own rule replaces the code's and the main
        // LLM's.
        if (version.isGateway()) {
          validateGateway(version, catalogue ? airlock : null, space, where);
          continue;
        }
        validateCode(version, where);
        if (catalogue && !blank(version.spec().llm())) {
          validateMainLlm(version, airlock, space, where);
        }
      }
    }

    private void validateRoleNames(List<String> roles, String where) {
      Names.roleProblems(roles)
          .forEach(problem -> problems.add(where + ": spec.access.roles " + problem));
    }

    /**
     * Who may ask besides holders of the space's roles: any roles of its own, at least one calling
     * client, and any machine clients; and the clients that may call its tools. The tool callers
     * are matched exactly, as the machine clients are: a {@code *} would open the tools to clients
     * nobody named.
     */
    private void validateAirlockAccess(AirlockDocument.Access access, String where) {
      List<String> callers = access == null ? List.of() : access.callers();
      validateRoleNames(access == null ? List.of() : access.roles(), where);
      if (callers.isEmpty()) {
        problems.add(where + ": spec.access.callers " + Names.NO_CALLER);
      }
      validateNames("client", callers, where + ": spec.access.callers");
      Names.clientProblems(access == null ? List.of() : access.clients())
          .forEach(problem -> problems.add(where + ": spec.access.clients " + problem));
      Names.clientProblems(access == null ? List.of() : access.toolCallers())
          .forEach(problem -> problems.add(where + ": spec.access.toolCallers " + problem));
    }

    /** Kept for no day is not kept: keep says whether, so the days are at least one. */
    private void validateConversations(AirlockDocument.Conversations conversations, String where) {
      if (conversations != null
          && conversations.retentionDays() != null
          && conversations.retentionDays() < 1) {
        problems.add(where + ": spec.conversations.retentionDays must be at least 1");
      }
    }

    /**
     * The block alone, as written: what it names that does not hold now (a version that cannot
     * lend, a tool it lacks, an airlock not in its space) is the controller's to tell, and lends
     * nothing or less. An airlock stands in one entry, whatever the spaces, so what it is lent
     * never depends on which entry is read. A tool with a {@code /} is a borrowed one, never lent
     * onward; a {@code *} is no wildcard, since it would lend tools nobody named.
     */
    private void validateLending(AirlockDocument airlock, String where) {
      AirlockDocument.Lending lending = airlock.spec().lending();
      if (lending == null) {
        return;
      }
      if (blank(lending.version())) {
        if (!lending.to().isEmpty()) {
          problems.add(where + ": spec.lending.version is required");
        }
      } else if (!Names.VERSION_LABEL.matcher(lending.version()).matches()) {
        problems.add(
            where + ": spec.lending.version " + lending.version() + ": " + Names.VERSION_RULE);
      }
      Set<String> seen = new HashSet<>();
      Set<String> repeated = new LinkedHashSet<>();
      for (int i = 0; i < lending.to().size(); i++) {
        AirlockDocument.Borrower borrower = lending.to().get(i);
        String entry = where + ": spec.lending.to[" + i + "]";
        if (blank(borrower.space())) {
          problems.add(entry + ".space is required");
        } else if (!Names.SLUG.matcher(borrower.space()).matches()) {
          problems.add(entry + ".space " + borrower.space() + ": " + Names.SLUG_RULE);
        }
        if (blank(borrower.airlock())) {
          problems.add(entry + ".airlock is required");
        } else {
          if (!Names.SLUG.matcher(borrower.airlock()).matches()) {
            problems.add(entry + ".airlock " + borrower.airlock() + ": " + Names.SLUG_RULE);
          } else if (borrower.airlock().equals(airlock.name())) {
            problems.add(
                entry
                    + ".airlock "
                    + borrower.airlock()
                    + " is this airlock: an airlock cannot lend to itself");
          }
          if (!seen.add(borrower.airlock())) {
            repeated.add(borrower.airlock());
          }
        }
        validateLentTools(borrower.tools(), entry + ".tools");
      }
      repeated.forEach(
          borrowed -> problems.add(where + ": spec.lending.to lists " + borrowed + " twice"));
    }

    private void validateLentTools(List<String> tools, String at) {
      if (tools.isEmpty()) {
        problems.add(at + " needs at least one tool");
        return;
      }
      validateNames("name", tools, at);
      tools.stream()
          .filter(tool -> tool.contains("/"))
          .distinct()
          .forEach(tool ->
              problems.add(at + " " + tool + " is a borrowed tool: no tool is lent onward"));
      if (tools.contains("*")) {
        problems.add(at + " * is no wildcard: list each tool");
      }
    }

    /**
     * The Airlock the version names, or null. The name is checked only against a known airlock and
     * a valid label: a typo in either would otherwise also read as a wrong name.
     */
    private AirlockDocument validateIdentity(AirlockVersionDocument version, String where) {
      AirlockVersionDocument.Spec spec = version.spec();
      AirlockDocument airlock = blank(spec.airlock()) ? null : airlocks.get(spec.airlock());
      if (blank(spec.airlock())) {
        problems.add(where + ": spec.airlock is required");
      } else if (airlock == null) {
        problems.add(where + ": spec.airlock " + spec.airlock() + " is no Airlock");
      }
      String name = spec.airlock() + "-" + spec.version();
      if (blank(spec.version())) {
        problems.add(where + ": spec.version is required");
      } else if (!Names.VERSION_LABEL.matcher(spec.version()).matches()) {
        problems.add(where + ": spec.version " + spec.version() + ": " + Names.VERSION_RULE);
      } else if (airlock != null && !version.name().equals(name)) {
        problems.add(where + ": metadata.name must be " + name);
      }
      return airlock;
    }

    /**
     * What an exchange runs, in its order: a chat version always names its llm and its prompt, a
     * gateway neither ({@link #validateGateway}).
     */
    private void validateVersion(AirlockVersionDocument version, String where) {
      AirlockVersionDocument.Spec spec = version.spec();
      validateNames(
          "name",
          version.contextPreparatorHandlers(),
          where + ": spec.preLLM.contextPreparator.handlers");
      validateNames(
          "name", version.memoryHandlers(), where + ": spec.preLLM.conversationMemory.handlers");
      if (!version.isGateway() && blank(spec.llm())) {
        problems.add(where + ": spec.llm is required");
      }
      if (!version.isGateway() && blank(spec.prompt())) {
        problems.add(where + ": spec.prompt is required");
      }
      validateNames("name", spec.tools(), where + ": spec.tools");
      BorrowedTool.problems(spec.tools())
          .forEach(problem -> problems.add(where + ": spec.tools " + problem));
      validateLlms(spec.llms(), where + ": spec.llms");
      validateNames(
          "name", version.verifierHandlers(), where + ": spec.postLLM.answerVerifier.handlers");
      validateDraft(spec.draft(), where);
    }

    /**
     * A draft names its testers, even when it names none: a draft whose list is missing is refused,
     * never read as a version that is no draft, which would answer everyone its airlock admits.
     */
    private void validateDraft(AirlockVersionDocument.Draft draft, String where) {
      if (draft == null) {
        return;
      }
      if (draft.testers() == null) {
        problems.add(where + ": spec.draft.testers is required");
        return;
      }
      Names.emailProblems(draft.testers())
          .forEach(problem -> problems.add(where + ": spec.draft.testers " + problem));
    }

    /**
     * A gateway sends the caller's messages to the models it names, which its airlock sees. A
     * version is a chat version or a gateway, so each field of a chat version beside the block is
     * told; an empty list is no field, the backend writes one on every version. A gateway is never
     * a draft: a tester is an e-mail, which an identity a client names does not have.
     *
     * @param airlock its airlock, null when the catalogue cannot be resolved: an unknown airlock or
     *     space is told already, and its models are then not looked up
     */
    private void validateGateway(
        AirlockVersionDocument version,
        AirlockDocument airlock,
        SpaceDocument space,
        String where) {
      AirlockVersionDocument.Spec spec = version.spec();
      Map<String, Boolean> chatFields = new LinkedHashMap<>();
      chatFields.put("llm", spec.llm() != null);
      chatFields.put("prompt", spec.prompt() != null);
      chatFields.put("tools", !spec.tools().isEmpty());
      chatFields.put(
          "preLLM",
          !version.contextPreparatorHandlers().isEmpty() || !version.memoryHandlers().isEmpty());
      chatFields.put("postLLM", !version.verifierHandlers().isEmpty());
      chatFields.put("jar", spec.jar() != null);
      chatFields.forEach((field, present) -> {
        if (present) {
          problems.add(
              where
                  + ": spec.gateway with spec."
                  + field
                  + ": a version is a chat version or a gateway");
        }
      });
      if (spec.draft() != null) {
        problems.add(where + ": spec.gateway with spec.draft: a gateway is never a draft");
      }
      List<String> models = spec.gateway().models();
      if (models.isEmpty()) {
        problems.add(where + ": spec.gateway.models needs at least one model");
      }
      Set<String> catalogue =
          airlock == null
              ? null
              : new Configuration(null, global(), spaces, airlocks, airlockVersions)
                  .llmsOf(version.name()).stream().map(Llm::id).collect(Collectors.toSet());
      Set<String> seen = new HashSet<>();
      Set<String> repeated = new LinkedHashSet<>();
      for (String model : models) {
        if (!seen.add(model)) {
          repeated.add(model);
        } else if (!Names.LLM_ID.matcher(model).matches()) {
          problems.add(where + ": spec.gateway.models " + model + ": " + Names.LLM_ID_RULE);
        } else if (catalogue != null && !catalogue.contains(model)) {
          problems.add(
              where
                  + ": spec.gateway.models "
                  + model
                  + " is no model of it, of Airlock "
                  + airlock.name()
                  + ", of Space "
                  + space.name()
                  + " or of AIsolate");
        }
      }
      repeated.forEach(
          model -> problems.add(where + ": spec.gateway.models " + model + " is listed twice"));
      Names.clientProblems(spec.gateway().onBehalfOf())
          .forEach(problem -> problems.add(where + ": spec.gateway.onBehalfOf " + problem));
    }

    /**
     * Its own tools and its handlers are the code's: none without a jar, only the jar's tools with
     * one. A borrowed tool is the lending airlock's, so a version without code may list one.
     */
    private void validateCode(AirlockVersionDocument version, String where) {
      AirlockVersionDocument.Jar jar = version.spec().jar();
      if (jar == null) {
        if (Stream.of(
                version.ownTools(),
                version.contextPreparatorHandlers(),
                version.memoryHandlers(),
                version.verifierHandlers())
            .anyMatch(names -> !names.isEmpty())) {
          problems.add(where + ": lists tools or handlers but has no jar");
        }
        return;
      }
      if (blank(jar.digest())) {
        problems.add(where + ": spec.jar.digest is required");
      }
      if (jar.language() != null
          && !jar.language().equals(AirlockVersionDocument.Jar.JAVA)
          && !jar.python()) {
        problems.add(where + ": spec.jar.language " + jar.language() + " is not java or python");
      }
      Names.notInCode("a tool", version.ownTools(), jar.tools())
          .forEach(problem -> problems.add(where + ": spec.tools " + problem));
    }

    /** The LLM that answers is defined on the version, its airlock, its space or globally. */
    private void validateMainLlm(
        AirlockVersionDocument version,
        AirlockDocument airlock,
        SpaceDocument space,
        String where) {
      Configuration resolved = new Configuration(null, global(), spaces, airlocks, airlockVersions);
      if (resolved.mainLlmOf(version.name()) == null) {
        problems.add(
            where
                + ": llm "
                + version.spec().llm()
                + " is no model of it, of Airlock "
                + airlock.name()
                + ", of Space "
                + space.name()
                + " or of AIsolate");
      }
    }

    /**
     * An LLM has every field; one list holds an id once, a nearer one replaces it by design. A
     * Bedrock one also names its Secret and a URL whose host names its Region: the pod could not
     * call it otherwise, and refuses to start.
     */
    private void validateLlms(List<Llm> llms, String at) {
      Set<String> ids = new HashSet<>();
      for (int i = 0; i < llms.size(); i++) {
        Llm llm = llms.get(i);
        String entry = at + "[" + i + "]";
        if (blank(llm.id())) {
          problems.add(entry + ".id is required");
        } else if (!Names.LLM_ID.matcher(llm.id()).matches()) {
          problems.add(entry + ".id " + llm.id() + ": " + Names.LLM_ID_RULE);
        } else if (!ids.add(llm.id())) {
          problems.add(entry + ".id " + llm.id() + " is listed twice");
        }
        String provider = AirlockVersionDocument.providerProblem(llm.provider());
        if (blank(llm.provider())) {
          problems.add(entry + ".provider is required");
        } else if (provider != null) {
          problems.add(entry + ".provider " + provider);
        }
        if (blank(llm.url())) {
          problems.add(entry + ".url is required");
        }
        validateUrl(llm.url(), entry + ".url");
        if (blank(llm.model())) {
          problems.add(entry + ".model is required");
        }
        if (AirlockVersionDocument.BEDROCK.equals(llm.provider())) {
          validateBedrock(llm, entry);
        }
      }
    }

    private void validateBedrock(Llm llm, String entry) {
      if (blank(llm.secretRef())) {
        problems.add(
            entry
                + ".secretRef is required: a Bedrock model's access keys are in its Secret, so it"
                + " is defined on AIsolate, a space or an airlock");
      }
      if (!blank(llm.url()) && BedrockModels.region(llm.url()) == null) {
        problems.add(entry + ".url " + BedrockModels.REGION_RULE);
      }
    }

    /** One list holds an id once; the same id on a deeper document replaces it, by design. */
    private void validateDataSources(List<DataSource> dataSources, String at) {
      Set<String> ids = new HashSet<>();
      for (int i = 0; i < dataSources.size(); i++) {
        DataSource dataSource = dataSources.get(i);
        String entry = at + "[" + i + "]";
        if (blank(dataSource.id())) {
          problems.add(entry + ".id is required");
        } else if (!Names.DATA_SOURCE_ID.matcher(dataSource.id()).matches()) {
          problems.add(entry + ".id " + dataSource.id() + ": " + Names.DATA_SOURCE_ID_RULE);
        } else if (!ids.add(dataSource.id())) {
          problems.add(entry + ".id " + dataSource.id() + " is listed twice");
        }
        validateUrl(dataSource.url(), entry + ".url");
      }
    }

    private void validateNames(String noun, List<String> names, String at) {
      Names.problems(noun, names).forEach(problem -> problems.add(at + " " + problem));
    }

    private void validateUrl(String url, String at) {
      String problem = blank(url) ? null : Urls.problem(url);
      if (problem != null) {
        problems.add(at + " " + problem);
      }
    }
  }
}
