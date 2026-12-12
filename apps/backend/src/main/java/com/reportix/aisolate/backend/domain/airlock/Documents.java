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
 * tools once a deploy brought them, or a gateway's block alone, or a connector's block and its
 * tools. A version built in the AIsolate UI is rendered from what it runs ({@link Effective}): the
 * handlers and the current code of the version it follows; while it is a draft its document names
 * its testers, and one that runs nothing has no document.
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
   * first). A connector's carries its block, its tools and its models' list, which its form keeps
   * empty, and nothing else: no stage, model that answers, prompt, code, draft or gateway.
   *
   * @param effective what the version runs, a built version's handlers and code included
   * @param row the version's own row: its name, its description and what it records when built
   */
  public static AirlockVersionDocument toAirlockVersion(
      Effective effective, AirlockVersionRepository.Row row) {
    VersionFormDTO form = effective.form();
    JarInspector.Contents jar = effective.jar();
    boolean chat = form.isChat();
    boolean connector = form.isConnector();
    return new AirlockVersionDocument(
        new Metadata(row.name()),
        new AirlockVersionDocument.Spec(
            row.airlockId(),
            row.version(),
            row.description(),
            chat ? preLlm(form) : null,
            connector ? null : orNull(form.llm()),
            // A chat version's prompt is rendered as stored; a gateway's blank one leaves its
            // document, and a connector has none
            chat ? form.prompt() : connector ? null : orNull(form.prompt()),
            form.tools(),
            chat ? postLlm(form) : null,
            LlmFormDTO.toLlms(form.llms()),
            jar == null || connector ? null : toJar(jar),
            connector ? null : toDraft(row.built()),
            form.isGateway() ? toGateway(form.gateway()) : null,
            connector ? toConnector(form.connector()) : null));
  }

  /**
   * The form as the document it would write, every field it holds, as {@link
   * com.reportix.aisolate.config.ConnectorRules} reads a document: the model that answers and the
   * prompt null when blank, since a form cannot tell a prompt written blank from none; the handler
   * and model lists as they are, empty or not; the code's digest, tools and language when there is
   * code; the gateway's and the connector's blocks as given; never a draft, which no form makes.
   *
   * @param jar the version's code, the stored one or the one a deploy brings; null for none
   */
  public static AirlockVersionDocument asWritten(
      String airlockId, VersionFormDTO form, JarInspector.Contents jar) {
    return new AirlockVersionDocument(
        new Metadata(airlockId + "-" + form.version()),
        new AirlockVersionDocument.Spec(
            airlockId,
            form.version(),
            form.description(),
            preLlm(form),
            blankToNull(form.llm()),
            blankToNull(form.prompt()),
            form.tools(),
            postLlm(form),
            LlmFormDTO.toLlms(form.llms()),
            jar == null ? null : toJar(jar),
            null,
            form.gateway() == null ? null : toGateway(form.gateway()),
            form.connector() == null ? null : toConnector(form.connector())));
  }

  private static AirlockVersionDocument.PreLlm preLlm(VersionFormDTO form) {
    return new AirlockVersionDocument.PreLlm(
        new AirlockVersionDocument.ContextPreparator(form.contextPreparators()),
        new AirlockVersionDocument.ConversationMemory(form.memoryHandlers()));
  }

  private static AirlockVersionDocument.PostLlm postLlm(VersionFormDTO form) {
    return new AirlockVersionDocument.PostLlm(
        new AirlockVersionDocument.AnswerVerifier(form.verifiers()));
  }

  private static AirlockVersionDocument.Jar toJar(JarInspector.Contents jar) {
    return new AirlockVersionDocument.Jar(jar.digest(), jar.toolNames(), documentLanguage(jar));
  }

  private static AirlockVersionDocument.Gateway toGateway(VersionFormDTO.Gateway gateway) {
    return new AirlockVersionDocument.Gateway(gateway.models(), gateway.onBehalfOf());
  }

  private static AirlockVersionDocument.Connector toConnector(VersionFormDTO.Connector connector) {
    return new AirlockVersionDocument.Connector(connector.toolServer());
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

  /** {@link #orNull}, a text of spaces alone counted blank too: a form's prompt is not stripped. */
  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value;
  }

  private Documents() {}
}
