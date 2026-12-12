package com.reportix.aisolate.backend.domain.airlock;

import com.reportix.aisolate.backend.domain.builder.Effective;
import com.reportix.aisolate.backend.domain.deploy.JarInspector;
import com.reportix.aisolate.backend.domain.space.Space;
import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.DataSource;
import com.reportix.aisolate.config.Metadata;
import com.reportix.aisolate.config.SpaceDocument;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The rows of one space as {@code aisolate.dev/v1} documents, the shapes the AIsolate UI defines:
 * the Space with its roles, LLMs and data sources; every Airlock naming its space, with who may ask
 * it besides the space's roles and who may call its tools, its own LLMs and data sources, what it
 * keeps of conversations, what it lends and its tool servers, versions or not; and every
 * AirlockVersion naming its airlock, what runs, from its definition, with its code's digest and
 * tools once a deploy brought them, or a gateway's block alone. A version built in the AIsolate UI
 * is rendered from what it runs ({@link Effective}): the handlers and the current code of the
 * version it follows; while it is a draft its document names its testers, and one that runs nothing
 * has no document.
 */
public final class Documents {

  /**
   * @param versions every version of the space's airlocks: a built version is rendered from the row
   *     of the version it follows, which is among them
   * @return the Space, then the Airlocks, then the AirlockVersions of the versions that run: the
   *     Global is the install's, applied once, not per space
   */
  public static List<Object> toDocuments(
      Space space, List<Airlock> airlocks, List<AirlockVersionRepository.Row> versions) {
    List<Object> documents = new ArrayList<>();
    documents.add(toSpace(space));
    airlocks.forEach(airlock -> documents.add(toAirlock(airlock)));
    Map<String, AirlockVersionRepository.Row> byLabel =
        versions.stream()
            .collect(Collectors.toMap(AirlockVersionRepository.Row::label, Function.identity()));
    for (AirlockVersionRepository.Row row : versions) {
      Effective.of(row, version -> byLabel.get(row.airlockId() + "/" + version))
          .ifPresent(effective -> documents.add(toAirlockVersion(effective, row)));
    }
    return documents;
  }

  public static SpaceDocument toSpace(Space space) {
    return new SpaceDocument(
        new Metadata(space.id()),
        new SpaceDocument.Spec(
            space.name(),
            space.description(),
            new SpaceDocument.Access(space.roles()),
            LlmFormDTO.toLlms(space.llms()),
            toDataSources(space.dataSources())));
  }

  public static AirlockDocument toAirlock(Airlock airlock) {
    return new AirlockDocument(
        new Metadata(airlock.id()),
        new AirlockDocument.Spec(
            airlock.spaceId(),
            airlock.name(),
            airlock.description(),
            new AirlockDocument.Access(
                airlock.roles(), airlock.callers(), airlock.clients(), airlock.toolCallers()),
            LlmFormDTO.toLlms(airlock.llms()),
            toDataSources(airlock.dataSources()),
            toConversations(airlock.conversations()),
            // Null leaves no key, so an airlock that lends nothing renders, and hashes to a
            // revision, as it did before the block.
            airlock.lending() == null ? null : airlock.lending().toDocument(),
            toToolServers(airlock.toolServers())));
  }

  /**
   * Null for an airlock that defines none, so its document has no such key: an empty list would be
   * written, and give every airlock another revision. Each entry names its Secret, never the
   * secret.
   */
  private static List<AirlockDocument.ToolServer> toToolServers(List<ToolServerFormDTO> rows) {
    return rows.isEmpty() ? null : rows.stream().map(ToolServerFormDTO::toToolServer).toList();
  }

  /**
   * Null for an airlock that keeps none and names no days, so its document has no such key: one
   * more key would give every airlock stored before the setting another revision, and restart its
   * pods on the upgrade.
   */
  private static AirlockDocument.Conversations toConversations(ConversationsFormDTO form) {
    return ConversationsFormDTO.OFF.equals(form)
        ? null
        : new AirlockDocument.Conversations(form.keep(), form.retentionDays());
  }

  /**
   * One version that runs as its document: the flat definition, grouped as the CRD holds it. A
   * draft, and a version that awaits approval, carries its testers, so its pods admit them alone. A
   * gateway's carries its block and nothing of a chat version: no handler stage, model that
   * answers, prompt or tool, which the loader refuses beside the block (its form refuses them
   * first).
   *
   * @param effective what the version runs, a built version's handlers and code included
   * @param row the version's own row: its name, its description and what it records when built
   */
  public static AirlockVersionDocument toAirlockVersion(
      Effective effective, AirlockVersionRepository.Row row) {
    VersionFormDTO form = effective.form();
    JarInspector.Contents jar = effective.jar();
    boolean gateway = form.isGateway();
    return new AirlockVersionDocument(
        new Metadata(row.name()),
        new AirlockVersionDocument.Spec(
            row.airlockId(),
            row.version(),
            row.description(),
            gateway
                ? null
                : new AirlockVersionDocument.PreLlm(
                    new AirlockVersionDocument.ContextPreparator(form.contextPreparators()),
                    new AirlockVersionDocument.ConversationMemory(form.memoryHandlers())),
            orNull(form.llm()),
            // A gateway's blank prompt leaves its document; a chat version's is rendered as stored
            gateway ? orNull(form.prompt()) : form.prompt(),
            form.tools(),
            gateway
                ? null
                : new AirlockVersionDocument.PostLlm(
                    new AirlockVersionDocument.AnswerVerifier(form.verifiers())),
            LlmFormDTO.toLlms(form.llms()),
            jar == null
                ? null
                : new AirlockVersionDocument.Jar(
                    jar.digest(), jar.toolNames(), documentLanguage(jar)),
            toDraft(row.built()),
            gateway
                ? new AirlockVersionDocument.Gateway(
                    form.gateway().models(), form.gateway().onBehalfOf())
                : null));
  }

  /**
   * The block that keeps a draft to its testers; null for a version everyone its airlock admits may
   * ask. A draft whose row names no testers is rendered as one nobody can ask: left without the
   * block it would answer everyone.
   */
  private static AirlockVersionDocument.Draft toDraft(AirlockVersionRepository.Built built) {
    if (built == null || !built.isDraft()) {
      return null;
    }
    return new AirlockVersionDocument.Draft(built.testers() == null ? List.of() : built.testers());
  }

  /**
   * {@code python} for Python code; null for a jar, so a Java version's document, and its revision,
   * stay as they were before languages.
   */
  public static String documentLanguage(JarInspector.Contents code) {
    return AirlockVersionDocument.Jar.PYTHON.equals(code.language()) ? code.language() : null;
  }

  private static List<DataSource> toDataSources(List<DataSourceFormDTO> rows) {
    return rows.stream().map(DataSourceFormDTO::toDataSource).toList();
  }

  /** A blank optional field leaves the document instead of reading as a value. */
  private static String orNull(String value) {
    return value == null || value.isEmpty() ? null : value;
  }

  private Documents() {}
}
