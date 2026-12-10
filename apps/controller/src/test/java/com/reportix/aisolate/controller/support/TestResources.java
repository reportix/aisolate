package com.reportix.aisolate.controller.support;

import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.BorrowedTool;
import com.reportix.aisolate.config.Configuration;
import com.reportix.aisolate.config.ConfigurationLoader;
import com.reportix.aisolate.config.DataSource;
import com.reportix.aisolate.config.GlobalDocument;
import com.reportix.aisolate.config.Llm;
import com.reportix.aisolate.config.SpaceDocument;
import com.reportix.aisolate.controller.api.v1.Airlock;
import com.reportix.aisolate.controller.api.v1.AirlockVersion;
import com.reportix.aisolate.controller.api.v1.Global;
import com.reportix.aisolate.controller.api.v1.Space;
import io.fabric8.kubernetes.api.model.ObjectMeta;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import java.nio.file.Path;
import java.util.List;
import java.util.function.UnaryOperator;

/** The fixture documents as the custom resources the backend applies. */
public final class TestResources {

  public static final String NS = "aisolate";

  public static final Configuration FIXTURES =
      ConfigurationLoader.load(Path.of("src/test/resources/documents"));

  /** The jar of every {@link #chatVersion}: the release serves a {@code sha256:<hex>} alone. */
  private static final String DIGEST =
      "sha256:3f1c9a4e7b2d8065c1e4a9f3b7d2e8c6a5f0b9d4e3c2a1f8b7e6d5c4a3b2f1e0";

  public static Global global() {
    return global(FIXTURES.global().spec());
  }

  public static List<Space> spaces() {
    return FIXTURES.spaces().values().stream().map(d -> space(d.name(), d.spec())).toList();
  }

  public static List<Airlock> airlocks() {
    return FIXTURES.airlocks().values().stream().map(d -> airlock(d.name(), d.spec())).toList();
  }

  public static List<AirlockVersion> versions() {
    return FIXTURES.airlockVersions().values().stream()
        .map(d -> version(d.name(), d.spec()))
        .toList();
  }

  /** The Global, versions, then airlocks, then the space: the backend's apply order. */
  public static void applyFixtures(KubernetesClient client) {
    client.resource(global()).create();
    versions().forEach(v -> client.resource(v).create());
    airlocks().forEach(a -> client.resource(a).create());
    spaces().forEach(s -> client.resource(s).create());
  }

  /** {@code version} redeployed with a digest no pod accepts: the release leaves it out. */
  public static void breakJarDigest(KubernetesClient client, String version) {
    updateVersion(
        client,
        version,
        s -> withJar(s, new AirlockVersionDocument.Jar("not-a-digest", s.jar().tools(), null)));
  }

  /** The AirlockVersion {@code name} as the cluster holds it, its spec changed. */
  public static void updateVersion(
      KubernetesClient client, String name, UnaryOperator<AirlockVersionDocument.Spec> change) {
    AirlockVersion v = client.resources(AirlockVersion.class).inNamespace(NS).withName(name).get();
    v.setSpec(change.apply(v.getSpec()));
    client.resource(v).update();
  }

  /** The Airlock {@code name} as the cluster holds it, its spec changed. */
  public static void updateAirlock(
      KubernetesClient client, String name, UnaryOperator<AirlockDocument.Spec> change) {
    Airlock a = client.resources(Airlock.class).inNamespace(NS).withName(name).get();
    a.setSpec(change.apply(a.getSpec()));
    client.resource(a).update();
  }

  public static AirlockVersionDocument.Spec withJar(
      AirlockVersionDocument.Spec s, AirlockVersionDocument.Jar jar) {
    return new AirlockVersionDocument.Spec(
        s.airlock(),
        s.version(),
        s.description(),
        s.preLLM(),
        s.llm(),
        s.prompt(),
        s.tools(),
        s.postLLM(),
        s.llms(),
        jar,
        s.draft(),
        s.gateway());
  }

  public static AirlockVersionDocument.Spec withTools(
      AirlockVersionDocument.Spec s, List<String> tools) {
    return new AirlockVersionDocument.Spec(
        s.airlock(),
        s.version(),
        s.description(),
        s.preLLM(),
        s.llm(),
        s.prompt(),
        tools,
        s.postLLM(),
        s.llms(),
        s.jar(),
        s.draft(),
        s.gateway());
  }

  public static AirlockVersionDocument.Spec withVersionLlms(
      AirlockVersionDocument.Spec s, List<Llm> llms) {
    return new AirlockVersionDocument.Spec(
        s.airlock(),
        s.version(),
        s.description(),
        s.preLLM(),
        s.llm(),
        s.prompt(),
        s.tools(),
        s.postLLM(),
        llms,
        s.jar(),
        s.draft(),
        s.gateway());
  }

  public static AirlockVersionDocument.Spec withDraft(
      AirlockVersionDocument.Spec s, AirlockVersionDocument.Draft draft) {
    return new AirlockVersionDocument.Spec(
        s.airlock(),
        s.version(),
        s.description(),
        s.preLLM(),
        s.llm(),
        s.prompt(),
        s.tools(),
        s.postLLM(),
        s.llms(),
        s.jar(),
        draft,
        s.gateway());
  }

  /**
   * A gateway of {@code airlock} labelled {@code version}, serving {@code models}: none of a chat
   * version's fields, which the loader refuses beside the block.
   */
  public static AirlockVersionDocument.Spec gateway(
      String airlock, String version, List<String> models) {
    return new AirlockVersionDocument.Spec(
        airlock,
        version,
        "OpenAI's chat completions for the reporting system.",
        null,
        null,
        null,
        List.of(),
        null,
        List.of(),
        null,
        null,
        new AirlockVersionDocument.Gateway(models, List.of()));
  }

  /**
   * A connector of {@code airlock} labelled {@code version}, listing {@code tools} of its airlock's
   * tool server {@code toolServer}: none of a chat version's fields, which the loader refuses
   * beside the block.
   */
  public static AirlockVersionDocument.Spec connector(
      String airlock, String version, String toolServer, List<String> tools) {
    return new AirlockVersionDocument.Spec(
        airlock,
        version,
        null,
        null,
        null,
        null,
        tools,
        null,
        List.of(),
        null,
        null,
        null,
        new AirlockVersionDocument.Connector(toolServer));
  }

  /**
   * A chat version of {@code airlock} labelled {@code version}, answering with the global granite
   * and listing {@code tools}: its jar holds its own, never a borrowed {@code <airlock>/<tool>},
   * which is the lending airlock's.
   */
  public static AirlockVersionDocument.Spec chatVersion(
      String airlock, String version, List<String> tools) {
    return new AirlockVersionDocument.Spec(
        airlock,
        version,
        null,
        null,
        "granite",
        "You answer from the tools alone.",
        tools,
        null,
        List.of(),
        new AirlockVersionDocument.Jar(
            DIGEST, tools.stream().filter(tool -> !BorrowedTool.isBorrowed(tool)).toList(), null),
        null,
        null);
  }

  /** An airlock of {@code space} that any calling client may ask, with nothing of its own. */
  public static AirlockDocument.Spec airlockIn(String space) {
    return new AirlockDocument.Spec(
        space, null, null, new AirlockDocument.Access(List.of(), List.of("*")), null, null);
  }

  public static AirlockDocument.Spec withLlms(AirlockDocument.Spec s, List<Llm> llms) {
    return new AirlockDocument.Spec(
        s.space(),
        s.displayName(),
        s.description(),
        s.access(),
        llms,
        s.dataSources(),
        s.conversations(),
        s.lending(),
        s.toolServers());
  }

  public static AirlockDocument.Spec withDataSources(
      AirlockDocument.Spec s, List<DataSource> dataSources) {
    return new AirlockDocument.Spec(
        s.space(),
        s.displayName(),
        s.description(),
        s.access(),
        s.llms(),
        dataSources,
        s.conversations(),
        s.lending(),
        s.toolServers());
  }

  public static AirlockDocument.Spec withConversations(
      AirlockDocument.Spec s, AirlockDocument.Conversations conversations) {
    return new AirlockDocument.Spec(
        s.space(),
        s.displayName(),
        s.description(),
        s.access(),
        s.llms(),
        s.dataSources(),
        conversations,
        s.lending(),
        s.toolServers());
  }

  public static AirlockDocument.Spec withLending(
      AirlockDocument.Spec s, AirlockDocument.Lending lending) {
    return new AirlockDocument.Spec(
        s.space(),
        s.displayName(),
        s.description(),
        s.access(),
        s.llms(),
        s.dataSources(),
        s.conversations(),
        lending,
        s.toolServers());
  }

  /** {@code s} defining {@code toolServers}, the outside servers its connectors name. */
  public static AirlockDocument.Spec withToolServers(
      AirlockDocument.Spec s, List<AirlockDocument.ToolServer> toolServers) {
    return new AirlockDocument.Spec(
        s.space(),
        s.displayName(),
        s.description(),
        s.access(),
        s.llms(),
        s.dataSources(),
        s.conversations(),
        s.lending(),
        toolServers);
  }

  public static Global global(GlobalDocument.Spec spec) {
    Global g = new Global();
    g.setMetadata(meta(GlobalDocument.NAME));
    g.setSpec(spec);
    return g;
  }

  /**
   * A second team's Space beside the fixture's: the role of its own name, and the global LLMs and
   * data sources alone.
   */
  public static Space space(String name) {
    return space(
        name,
        new SpaceDocument.Spec(null, null, new SpaceDocument.Access(List.of(name)), null, null));
  }

  public static Space space(String name, SpaceDocument.Spec spec) {
    Space s = new Space();
    s.setMetadata(meta(name));
    s.setSpec(spec);
    return s;
  }

  public static Airlock airlock(String name, AirlockDocument.Spec spec) {
    Airlock a = new Airlock();
    a.setMetadata(meta(name));
    a.setSpec(spec);
    return a;
  }

  public static AirlockVersion version(String name, AirlockVersionDocument.Spec spec) {
    AirlockVersion v = new AirlockVersion();
    v.setMetadata(meta(name));
    v.setSpec(spec);
    return v;
  }

  private static ObjectMeta meta(String name) {
    return new ObjectMetaBuilder().withName(name).withNamespace(NS).build();
  }

  private TestResources() {}
}
