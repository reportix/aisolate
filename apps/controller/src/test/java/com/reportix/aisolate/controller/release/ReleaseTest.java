package com.reportix.aisolate.controller.release;

import static com.reportix.aisolate.controller.support.TestResources.FIXTURES;
import static com.reportix.aisolate.controller.support.TestResources.airlock;
import static com.reportix.aisolate.controller.support.TestResources.airlockIn;
import static com.reportix.aisolate.controller.support.TestResources.airlocks;
import static com.reportix.aisolate.controller.support.TestResources.chatVersion;
import static com.reportix.aisolate.controller.support.TestResources.connector;
import static com.reportix.aisolate.controller.support.TestResources.gateway;
import static com.reportix.aisolate.controller.support.TestResources.space;
import static com.reportix.aisolate.controller.support.TestResources.spaces;
import static com.reportix.aisolate.controller.support.TestResources.version;
import static com.reportix.aisolate.controller.support.TestResources.versions;
import static com.reportix.aisolate.controller.support.TestResources.withDataSources;
import static com.reportix.aisolate.controller.support.TestResources.withJar;
import static com.reportix.aisolate.controller.support.TestResources.withLlms;
import static com.reportix.aisolate.controller.support.TestResources.withToolServers;
import static com.reportix.aisolate.controller.support.TestResources.withVersionLlms;
import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.AirlockDocument.ToolServer;
import com.reportix.aisolate.config.AirlockVersionDocument.Gateway;
import com.reportix.aisolate.config.AirlockVersionDocument.Jar;
import com.reportix.aisolate.config.AirlockVersionDocument.Spec;
import com.reportix.aisolate.config.BedrockModels.CrossRegion;
import com.reportix.aisolate.config.DataSource;
import com.reportix.aisolate.config.GlobalDocument;
import com.reportix.aisolate.config.Llm;
import com.reportix.aisolate.config.SpaceDocument;
import com.reportix.aisolate.controller.api.v1.Airlock;
import com.reportix.aisolate.controller.api.v1.AirlockVersion;
import com.reportix.aisolate.controller.api.v1.Space;
import com.reportix.aisolate.controller.render.ControllerProperties;
import com.reportix.aisolate.controller.support.TestSettings;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What the release refuses beyond the loader: what the cluster needs to run a version. */
class ReleaseTest {

  private static final ControllerProperties.Egress EGRESS = TestSettings.SETTINGS.egress();
  private static final String OTLP = TestSettings.SETTINGS.otlpEndpoint();
  private static final boolean BACKEND = TestSettings.SETTINGS.auditEnabled();
  private static final CrossRegion CROSS_REGION =
      TestSettings.SETTINGS.llms().bedrock().crossRegion();
  private static final String HR = "hr-assistant";
  private static final String HR_V1 = "hr-assistant-v1";
  private static final String FF = "founders-finance";
  private static final String FF_V1 = "founders-finance-v1";
  private static final String GW = "hr-assistant-gw";
  private static final String HR_MINUTES = "hr-assistant-minutes";
  private static final String ARCHIVE = "archive";
  private static final String ARCHIVE_CONNECTOR = "archive-v1";
  private static final String ARCHIVE_CHAT = "archive-v2";
  private static final String PROXIED_TOOL_SERVER_URL =
      "https://" + TestSettings.PROXIED_HOST + "/mcp";
  private static final String ARCHIVE_SECRET = "hr-acme-archive-ts-archive-k3x9pa";
  private static final GlobalDocument GLOBAL = FIXTURES.global();
  private static final String BEDROCK_URL = "https://" + TestSettings.BEDROCK_HOST;
  private static final String UNMAPPED_BEDROCK_URL =
      "https://bedrock-runtime.us-east-1.amazonaws.com";
  private static final String ARN =
      "arn:aws:bedrock:eu-central-1:123456789012:inference-profile/eu.amazon.nova-micro-v1:0";

  static Stream<Arguments> incompleteDataSources() {
    AirlockDocument.Spec hr = FIXTURES.airlocks().get(HR).spec();
    DataSource ds = hr.dataSources().getFirst();
    return Stream.of(
        Arguments.of(
            withDataSources(hr, List.of(new DataSource(ds.id(), null, ds.secretRef()))),
            "dataSources[hr-documents].url is required"),
        Arguments.of(
            withDataSources(hr, List.of(new DataSource(" ", ds.url(), ds.secretRef()))),
            "spec.dataSources[0].id is required"));
  }

  @ParameterizedTest
  @MethodSource("incompleteDataSources")
  void givenIncompleteDataSource_whenLoaded_thenInvalidNamingTheField(
      AirlockDocument.Spec spec, String field) {
    // Arrange: the airlock's data source, which its version resolves
    List<Airlock> all = replaceAirlock(HR, s -> spec);

    // Act
    Release release =
        Release.of(
            "hr-acme", GLOBAL, spaces(), all, versions(), EGRESS, CROSS_REGION, OTLP, BACKEND);

    // Assert: said on the version (the loader's problem on the airlock, with its version), not
    // discovered from a crash-looping pod; its sibling serves
    assertThat(release.serves("AirlockVersion", HR_V1)).isFalse();
    assertThat(release.serves("AirlockVersion", FF_V1)).isTrue();
    assertThat(
            Stream.concat(
                    release.problemsOf("AirlockVersion", HR_V1).stream(),
                    release.problemsOf("Airlock", HR).stream())
                .toList())
        .anySatisfy(p -> assertThat(p).contains(field));
  }

  @Test
  void givenSpaceDataSourceWithoutSecret_whenLoaded_thenEachVersionResolvingItNamesIt() {
    // Arrange: founders-finance replaces acme_hr with its own; hr-assistant-v1 reads the space's
    List<Space> spaces =
        replaceSpace(s -> {
          DataSource ds = s.dataSources().getFirst();
          return withSpaceDataSources(s, List.of(new DataSource(ds.id(), ds.url(), null)));
        });

    // Act
    Release release =
        Release.of(
            "hr-acme", GLOBAL, spaces, airlocks(), versions(), EGRESS, CROSS_REGION, OTLP, BACKEND);

    // Assert: each version is told about the data sources it resolves, wherever they are defined;
    // one that resolves none of the broken ones still serves
    assertThat(release.problemsOf("AirlockVersion", HR_V1))
        .containsExactly(
            "AirlockVersion hr-assistant-v1: dataSources[acme_hr].secretRef is required");
    assertThat(release.problemsOf("AirlockVersion", FF_V1)).isEmpty();
    assertThat(release.serves("AirlockVersion", FF_V1)).isTrue();
  }

  @Test
  void givenVersionWithoutCode_whenLoaded_thenValid() {
    // Arrange: the version as the AIsolate UI saves it, before its first deploy
    List<AirlockVersion> all =
        replace(
            HR_V1,
            s ->
                new Spec(
                    s.airlock(),
                    s.version(),
                    s.description(),
                    null,
                    s.llm(),
                    s.prompt(),
                    List.of(),
                    null,
                    s.llms(),
                    null,
                    null,
                    null));

    // Act
    Release release =
        Release.of(
            "hr-acme", GLOBAL, spaces(), airlocks(), all, EGRESS, CROSS_REGION, OTLP, BACKEND);

    // Assert
    assertThat(release.valid()).isTrue();
    assertThat(release.serves("AirlockVersion", HR_V1)).isTrue();
    assertThat(release.problemsOf("AirlockVersion", HR_V1)).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "llm, http://ollama.elsewhere.example:11434, llms[granite].url",
    "dataSource, jdbc:postgresql://db.elsewhere.example:5432/hr, dataSources[hr-documents].url"
  })
  void givenUrlHostTheAdminDoesNotAllow_whenLoaded_thenInvalidNamingFieldAndHostOnly(
      String connection, String url, String field) {
    // Arrange: the version's own main LLM, or its airlock's data source
    List<AirlockVersion> versions =
        connection.equals("llm")
            ? replace(
                HR_V1,
                s ->
                    withVersionLlms(s, List.of(new Llm("granite", "ollama", url, "granite4.1:8b"))))
            : versions();
    List<Airlock> airlocks =
        connection.equals("llm")
            ? airlocks()
            : replaceAirlock(
                HR,
                a -> {
                  DataSource ds = a.dataSources().getFirst();
                  return withDataSources(a, List.of(new DataSource(ds.id(), url, ds.secretRef())));
                });

    // Act
    Release release =
        Release.of(
            "hr-acme", GLOBAL, spaces(), airlocks, versions, EGRESS, CROSS_REGION, OTLP, BACKEND);

    // Assert: the field and the host, never the URL
    assertThat(release.problemsOf("AirlockVersion", HR_V1))
        .singleElement()
        .satisfies(p ->
            assertThat(p)
                .startsWith("AirlockVersion hr-assistant-v1: " + field + ": the host ")
                .contains("elsewhere.example")
                .doesNotContain("11434")
                .doesNotContain("5432"));
  }

  @ParameterizedTest
  @CsvSource({"false, false", "true, true"})
  void givenGlobalLlmOnAnUnmappedHost_whenLoaded_thenLeftOutAndOnlyAVersionRunningItInvalid(
      boolean airlockDefinesIt, boolean serves) {
    // Arrange: the global granite, hr-assistant-v1's main LLM, on a host the admin did not map
    GlobalDocument global =
        withGlobalLlms(
            List.of(
                new Llm("granite", "ollama", "http://ollama.elsewhere.example:11434", "g"),
                GLOBAL.spec().llms().getLast()));
    List<Airlock> airlocks =
        airlockDefinesIt
            ? replaceAirlock(
                HR,
                a ->
                    withLlms(
                        a,
                        List.of(
                            new Llm(
                                "granite", "ollama", "http://host.minikube.internal:11434", "g"))))
            : airlocks();

    // Act
    Release release =
        Release.of(
            "hr-acme", global, spaces(), airlocks, versions(), EGRESS, CROSS_REGION, OTLP, BACKEND);
    Release.ServedGlobal served = Release.ServedGlobal.of(global, EGRESS, CROSS_REGION);

    // Assert: the Global is told; no catalog holds the entry; the other version serves
    assertThat(served.problems())
        .singleElement()
        .satisfies(p ->
            assertThat(p)
                .startsWith("llms[granite].url: the host ollama.elsewhere.example")
                .doesNotContain("11434"));
    assertThat(release.configuration().llmsOf(FF_V1)).extracting(Llm::id).doesNotContain("granite");
    assertThat(release.serves("AirlockVersion", HR_V1)).isEqualTo(serves);
    assertThat(release.problemsOf("AirlockVersion", HR_V1))
        .isEqualTo(
            serves
                ? List.of()
                : List.of(
                    "AirlockVersion hr-assistant-v1: llm granite: host ollama.elsewhere.example"
                        + " is not in platform.egress.hosts"));
  }

  @ParameterizedTest
  @CsvSource({
    "jdbc:postgresql://db.elsewhere.example:5432/audit, aisolate-ds-audit-log-j1k2l3,"
        + " 'dataSources[audit_log].url: the host db.elsewhere.example is not allowed'",
    "jdbc:postgresql://acme-db.aisolate.svc:5432/audit, '',"
        + " dataSources[audit_log].secretRef is required"
  })
  void givenGlobalDataSourceUnreachableOrWithoutSecret_whenLoaded_thenLeftOutAndEveryVersionServes(
      String url, String secretRef, String problem) {
    // Arrange
    GlobalDocument global =
        new GlobalDocument(
            GLOBAL.metadata(),
            new GlobalDocument.Spec(
                GLOBAL.spec().llms(), List.of(new DataSource("audit_log", url, secretRef))));

    // Act
    Release release =
        Release.of(
            "hr-acme",
            global,
            spaces(),
            airlocks(),
            versions(),
            EGRESS,
            CROSS_REGION,
            OTLP,
            BACKEND);

    // Assert
    assertThat(Release.ServedGlobal.of(global, EGRESS, CROSS_REGION).problems())
        .singleElement()
        .satisfies(p -> assertThat(p).startsWith(problem));
    assertThat(release.serves("AirlockVersion", HR_V1)).isTrue();
    assertThat(release.serves("AirlockVersion", FF_V1)).isTrue();
    assertThat(release.configuration().dataSourcesOf(HR_V1))
        .extracting(DataSource::id)
        .doesNotContain("audit_log");
  }

  @ParameterizedTest
  @CsvSource({
    "none, amazon.nova-micro-v1:0, ''",
    "none, eu.amazon.nova-micro-v1:0, 'eu.amazon.nova-micro-v1:0 is a geography profile, which"
        + " platform.llms.bedrock.crossRegion none does not admit'",
    "geography, eu.amazon.nova-micro-v1:0, ''",
    "geography, global.amazon.nova-micro-v1:0, 'global.amazon.nova-micro-v1:0 is a global"
        + " profile, which platform.llms.bedrock.crossRegion geography does not admit'",
    "any, " + ARN + ", ''",
    "geography, "
        + ARN
        + ", '"
        + ARN
        + " is no model id or profile AIsolate can place, which"
        + " platform.llms.bedrock.crossRegion geography does not admit'",
    "any, sa.amazon.nova-micro-v1:0, ''",
    "geography, sa.amazon.nova-micro-v1:0, 'sa.amazon.nova-micro-v1:0 is no model id or profile"
        + " AIsolate can place, which platform.llms.bedrock.crossRegion geography does not admit'",
    "none, newco.chat-v1, 'newco.chat-v1 is no model id or profile AIsolate can place, which"
        + " platform.llms.bedrock.crossRegion none does not admit'"
  })
  void givenACrossRegionSetting_whenAVersionSeesABedrockModel_thenServedOrInvalidNamingIt(
      String setting, String model, String problem) {
    // Arrange: hr-assistant's airlock gains nova, a Bedrock model behind the egress proxy
    Llm nova =
        new Llm("nova", "bedrock", BEDROCK_URL, model, "hr-acme-hr-assistant-llm-nova-m1n2o3");
    List<Airlock> airlocks =
        replaceAirlock(
            HR, a -> withLlms(a, Stream.concat(a.llms().stream(), Stream.of(nova)).toList()));

    // Act
    Release release =
        Release.of(
            "hr-acme",
            GLOBAL,
            spaces(),
            airlocks,
            versions(),
            EGRESS,
            CrossRegion.of(setting),
            OTLP,
            BACKEND);

    // Assert: a model the setting does not admit holds back the version that sees it, named; its
    // sibling, which does not see it, serves
    assertThat(release.serves("AirlockVersion", HR_V1)).isEqualTo(problem.isEmpty());
    assertThat(release.problemsOf("AirlockVersion", HR_V1))
        .isEqualTo(
            problem.isEmpty()
                ? List.of()
                : List.of("AirlockVersion hr-assistant-v1: llms[nova].model: " + problem));
    assertThat(release.serves("AirlockVersion", FF_V1)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {HR_V1, FF_V1})
  void givenASpaceBedrockModelOnAnUnmappedHostTheSettingRefuses_whenLoaded_thenTheHostComesFirst(
      String version) {
    // Arrange: the space gains nova, a global profile on a host the admin did not map
    Llm nova =
        new Llm(
            "nova",
            "bedrock",
            UNMAPPED_BEDROCK_URL,
            "global.amazon.nova-micro-v1:0",
            "hr-acme-llm-nova-d4e5f6");
    List<Space> spaces =
        replaceSpace(
            s -> withSpaceLlms(s, Stream.concat(s.llms().stream(), Stream.of(nova)).toList()));

    // Act
    Release release =
        Release.of(
            "hr-acme", GLOBAL, spaces, airlocks(), versions(), EGRESS, CROSS_REGION, OTLP, BACKEND);

    // Assert: every version sees it, and is told both: the host in its own words, then the model
    String at = "AirlockVersion " + version + ": llms[nova]";
    assertThat(release.valid()).isTrue();
    assertThat(release.serves("AirlockVersion", version)).isFalse();
    assertThat(release.problemsOf("AirlockVersion", version))
        .containsExactly(
            at
                + ".url: the host bedrock-runtime.us-east-1.amazonaws.com is not allowed: the admin"
                + " maps it in platform.egress.hosts or proxies it in"
                + " platform.egress.proxy.domains",
            at
                + ".model: global.amazon.nova-micro-v1:0 is a global profile, which"
                + " platform.llms.bedrock.crossRegion geography does not admit");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        BEDROCK_URL + "|''|''",
        UNMAPPED_BEDROCK_URL
            + "|llms[nova].url: the host bedrock-runtime.us-east-1.amazonaws.com is not allowed:"
            + " the admin maps it in platform.egress.hosts or proxies it in"
            + " platform.egress.proxy.domains"
            + "|AirlockVersion hr-assistant-v1: llm nova: host"
            + " bedrock-runtime.us-east-1.amazonaws.com is not in platform.egress.hosts"
      })
  void
      givenAGlobalBedrockModelTheSettingRefuses_whenLoaded_thenLeftOutAndOnlyAVersionAnsweringWithItInvalid(
          String url, String globalHostProblem, String versionHostProblem) {
    // Arrange: hr-assistant-v1 answers with the global nova, a global profile, behind the egress
    // proxy or on a host the admin did not map
    GlobalDocument global =
        withGlobalLlms(
            Stream.concat(
                    GLOBAL.spec().llms().stream(),
                    Stream.of(
                        new Llm(
                            "nova",
                            "bedrock",
                            url,
                            "global.amazon.nova-micro-v1:0",
                            "aisolate-llm-nova-p1q2r3")))
                .toList());
    List<AirlockVersion> versions = replace(HR_V1, s -> answeringWith(s, "nova"));
    String refused =
        "global.amazon.nova-micro-v1:0 is a global profile, which platform.llms.bedrock.crossRegion"
            + " geography does not admit";

    // Act
    Release release =
        Release.of(
            "hr-acme", global, spaces(), airlocks(), versions, EGRESS, CROSS_REGION, OTLP, BACKEND);
    Release.ServedGlobal served = Release.ServedGlobal.of(global, EGRESS, CROSS_REGION);

    // Assert: the Global is told, a host problem first; no catalog holds the entry; only the
    // version answering with it is held back
    assertThat(served.problems())
        .isEqualTo(lines(globalHostProblem, "llms[nova].model: " + refused));
    assertThat(release.configuration().llmsOf(FF_V1)).extracting(Llm::id).doesNotContain("nova");
    assertThat(release.serves("AirlockVersion", HR_V1)).isFalse();
    assertThat(release.problemsOf("AirlockVersion", HR_V1))
        .isEqualTo(
            lines(versionHostProblem, "AirlockVersion hr-assistant-v1: llm nova: " + refused));
    assertThat(release.serves("AirlockVersion", FF_V1)).isTrue();
  }

  @Test
  void givenOtlpEndpointOnAnUnmappedHost_whenLoaded_thenInvalidForEveryVersion() {
    // Arrange
    String endpoint = "http://otel-collector.observability.svc:4318";

    // Act
    Release release =
        Release.of(
            "hr-acme",
            GLOBAL,
            spaces(),
            airlocks(),
            versions(),
            EGRESS,
            CROSS_REGION,
            endpoint,
            BACKEND);

    // Assert: every version's pods would send there, so every one is told
    assertThat(release.valid()).isFalse();
    assertThat(release.problemsOf("AirlockVersion", HR_V1))
        .containsExactly(
            "platform.observability.otlpEndpoint host otel-collector.observability.svc is not in"
                + " platform.egress.hosts");
  }

  @ParameterizedTest
  @CsvSource({"true, true", "false, false"})
  void givenProxiedHost_whenLoaded_thenValidOnlyWhileTheProxyRuns(boolean enabled, boolean valid) {
    // Arrange: the space's qwen, which founders-finance-v1 runs, is behind the egress proxy
    ControllerProperties.Egress egress =
        TestSettings.withProxy(TestSettings.SETTINGS, enabled).egress();

    // Act
    Release release =
        Release.of(
            "hr-acme",
            GLOBAL,
            spaces(),
            airlocks(),
            versions(),
            egress,
            CROSS_REGION,
            OTLP,
            BACKEND);

    // Assert
    assertThat(release.serves("AirlockVersion", FF_V1)).isEqualTo(valid);
  }

  @ParameterizedTest
  @ValueSource(strings = {" ", "4d1e", "sha256:", "sha256:ABCD"})
  void givenJarWithoutSha256Digest_whenLoaded_thenTheVersionNamesIt(String digest) {
    // Arrange
    List<AirlockVersion> all =
        replace(HR_V1, s -> withJar(s, new Jar(digest, s.jar().tools(), null)));

    // Act
    Release release =
        Release.of(
            "hr-acme", GLOBAL, spaces(), airlocks(), all, EGRESS, CROSS_REGION, OTLP, BACKEND);

    // Assert: every pod that mounts the jar checks it against the digest
    assertThat(release.problemsOf("AirlockVersion", HR_V1))
        .singleElement()
        .satisfies(p -> assertThat(p).contains("spec.jar.digest"));
  }

  @Test
  void givenNamesTooLongForAService_whenLoaded_thenTheVersionNamesItsMcpServer() {
    // Arrange: a valid 41-character airlock name; hr-acme-<airlock>-v100-mcp-server makes 65
    String name = "airlock-" + "x".repeat(33);
    AirlockDocument.Spec a = FIXTURES.airlocks().get(HR).spec();
    Spec v1 = FIXTURES.airlockVersions().get(HR_V1).spec();
    List<Airlock> airlocks = List.of(airlock(name, a));
    List<AirlockVersion> versions =
        List.of(
            version(
                name + "-v100",
                new Spec(
                    name,
                    "v100",
                    v1.description(),
                    v1.preLLM(),
                    v1.llm(),
                    v1.prompt(),
                    v1.tools(),
                    v1.postLLM(),
                    v1.llms(),
                    v1.jar(),
                    v1.draft(),
                    v1.gateway())));

    // Act
    Release release =
        Release.of(
            "hr-acme", GLOBAL, spaces(), airlocks, versions, EGRESS, CROSS_REGION, OTLP, BACKEND);

    // Assert
    assertThat(release.problemsOf("AirlockVersion", name + "-v100"))
        .singleElement()
        .satisfies(
            p -> assertThat(p).contains("hr-acme-" + name + "-v100-mcp-server").contains("63"));
  }

  @Test
  void givenAirlockWithAnUnknownProvider_whenLoaded_thenItAndItsVersionsAloneAreLeftOut() {
    // Arrange: the loader's problem, attributed by file
    List<Airlock> airlocks =
        replaceAirlock(
            FF,
            a ->
                withLlms(
                    a,
                    List.of(
                        new Llm("gemma", "gpt", "http://host.minikube.internal:11434", "gemma3"))));

    // Act
    Release release =
        Release.of(
            "hr-acme", GLOBAL, spaces(), airlocks, versions(), EGRESS, CROSS_REGION, OTLP, BACKEND);

    // Assert: its version is told why; the other airlock and its version serve
    assertThat(release.problemsOf("Airlock", FF))
        .singleElement()
        .satisfies(p ->
            assertThat(p)
                .contains("spec.llms[0].provider gpt is not one of [ollama, openai, bedrock]"));
    assertThat(release.problemsOf("AirlockVersion", FF_V1))
        .containsExactly("its Airlock founders-finance is invalid");
    assertThat(release.serves("Airlock", HR)).isTrue();
    assertThat(release.serves("AirlockVersion", HR_V1)).isTrue();
    assertThat(release.problemsOf("AirlockVersion", HR_V1)).isEmpty();
  }

  @Test
  void givenBrokenOtherSpaceAndAVersionOfNoAirlock_whenLoaded_thenThisReleaseIsUntouched() {
    // Arrange: a space listing a blank role with an airlock of its own, and a version of a missing
    // airlock
    List<Space> spaces = new ArrayList<>(spaces());
    spaces.add(
        space(
            "broken",
            new SpaceDocument.Spec(
                "Broken", null, new SpaceDocument.Access(List.of(" ")), null, List.of())));
    List<Airlock> airlocks = new ArrayList<>(airlocks());
    airlocks.add(
        airlock(
            "broken-assistant", new AirlockDocument.Spec("broken", null, null, null, null, null)));
    List<AirlockVersion> versions = new ArrayList<>(versions());
    Spec v1 = FIXTURES.airlockVersions().get(HR_V1).spec();
    versions.add(
        version(
            "missing-v1",
            new Spec(
                "missing",
                v1.version(),
                v1.description(),
                v1.preLLM(),
                v1.llm(),
                v1.prompt(),
                v1.tools(),
                v1.postLLM(),
                v1.llms(),
                v1.jar(),
                v1.draft(),
                v1.gateway())));

    // Act
    Release mine =
        Release.of(
            "hr-acme", GLOBAL, spaces, airlocks, versions, EGRESS, CROSS_REGION, OTLP, BACKEND);
    Release broken =
        Release.of(
            "broken", GLOBAL, spaces, airlocks, versions, EGRESS, CROSS_REGION, OTLP, BACKEND);

    // Assert: each space is its own release; a version of no airlock is not an error
    assertThat(mine.valid()).isTrue();
    assertThat(mine.configuration().airlocks()).containsOnlyKeys(HR, FF);
    assertThat(mine.configuration().airlockVersions()).containsOnlyKeys(HR_V1, FF_V1, HR_MINUTES);
    assertThat(broken.problemsOf("Space", "broken"))
        .singleElement()
        .satisfies(p -> assertThat(p).contains("spec.access.roles"));
    assertThat(broken.valid()).isFalse();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void givenGateway_whenLoadedWithOrWithoutTheBackend_thenItServesOnlyWithItAndItsSiblingsServe(
      boolean backend) {
    // Arrange: a gateway of hr-assistant beside its chat version
    List<AirlockVersion> versions = withGatewayVersion(List.of("qwen"));

    // Act
    Release release =
        Release.of(
            "hr-acme", GLOBAL, spaces(), airlocks(), versions, EGRESS, CROSS_REGION, OTLP, backend);

    // Assert: without the backend only the stdout copy would remain, which holds digests in place
    // of the request and the answer
    assertThat(release.serves("AirlockVersion", GW)).isEqualTo(backend);
    assertThat(release.problemsOf("AirlockVersion", GW))
        .isEqualTo(
            backend
                ? List.of()
                : List.of(
                    "AirlockVersion hr-assistant-gw: a gateway needs AIsolate's backend, which"
                        + " keeps its audit lines whole; this install has none"));
    assertThat(release.serves("AirlockVersion", HR_V1)).isTrue();
    assertThat(release.serves("AirlockVersion", FF_V1)).isTrue();
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "an unmapped host|granite|http://ollama.elsewhere.example:11434|granite4.1:8b"
            + "|host ollama.elsewhere.example is not in platform.egress.hosts",
        "a profile the setting refuses|nova|"
            + BEDROCK_URL
            + "|global.amazon.nova-micro-v1:0"
            + "|global.amazon.nova-micro-v1:0 is a global profile, which"
            + " platform.llms.bedrock.crossRegion geography does not admit"
      })
  void givenAGatewayModelTheGlobalLeftOut_whenLoaded_thenTheGatewayIsHeldBackToldWhy(
      String reason, String id, String url, String model, String why) {
    // Arrange: the global entry the gateway names, beside the space's qwen it names too
    GlobalDocument global =
        withGlobalLlms(
            Stream.concat(
                    GLOBAL.spec().llms().stream().filter(llm -> !llm.id().equals(id)),
                    Stream.of(
                        new Llm(
                            id,
                            id.equals("nova") ? "bedrock" : "ollama",
                            url,
                            model,
                            secretOf(id))))
                .toList());
    List<AirlockVersion> versions = withGatewayVersion(List.of(id, "qwen"));

    // Act
    Release release =
        Release.of(
            "hr-acme", global, spaces(), airlocks(), versions, EGRESS, CROSS_REGION, OTLP, BACKEND);

    // Assert: told as a chat version is told of its main model, naming the field it wrote; the
    // loader would only say the id resolves to nothing
    assertThat(release.serves("AirlockVersion", GW)).isFalse();
    assertThat(release.problemsOf("AirlockVersion", GW))
        .containsExactly("AirlockVersion hr-assistant-gw: gateway.models " + id + ": " + why);
    assertThat(release.serves("AirlockVersion", FF_V1)).isTrue();
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "an airlock model it does not name|model|qwen|''"
            + "|llms[mistral].url: the host ollama.elsewhere.example",
        "an airlock model it names|model|mistral|AirlockVersion hr-assistant-gw: llms[mistral].url:"
            + " the host ollama.elsewhere.example|llms[mistral].url: the host"
            + " ollama.elsewhere.example",
        "an airlock data source|dataSource|qwen|''"
            + "|dataSources[hr-documents].url: the host db.elsewhere.example"
      })
  void givenAnUnmappedAirlockModelOrDataSource_whenLoaded_thenAGatewayIsHeldBackOnlyForItsModel(
      String change, String connection, String models, String gatewayProblem, String chatProblem) {
    // Arrange: hr-assistant gains mistral on a host the admin did not map, or its data source
    // moves to one; its chat version sees and reads both
    List<Airlock> airlocks =
        replaceAirlock(
            HR,
            a ->
                connection.equals("model")
                    ? withLlms(
                        a,
                        Stream.concat(
                                a.llms().stream(),
                                Stream.of(
                                    new Llm(
                                        "mistral",
                                        "ollama",
                                        "http://ollama.elsewhere.example:11434",
                                        "mistral")))
                            .toList())
                    : withDataSources(
                        a,
                        List.of(
                            new DataSource(
                                "hr-documents",
                                "jdbc:postgresql://db.elsewhere.example:5432/hr",
                                a.dataSources().getFirst().secretRef()))));
    List<AirlockVersion> versions = withGatewayVersion(List.of(models));

    // Act
    Release release =
        Release.of(
            "hr-acme", GLOBAL, spaces(), airlocks, versions, EGRESS, CROSS_REGION, OTLP, BACKEND);

    // Assert: a gateway's pod is given its models alone, and is checked for those alone
    assertThat(release.serves("AirlockVersion", GW)).isEqualTo(gatewayProblem.isEmpty());
    if (gatewayProblem.isEmpty()) {
      assertThat(release.problemsOf("AirlockVersion", GW)).isEmpty();
    } else {
      assertThat(release.problemsOf("AirlockVersion", GW))
          .singleElement()
          .satisfies(p -> assertThat(p).startsWith(gatewayProblem));
    }
    assertThat(release.serves("AirlockVersion", HR_V1)).isFalse();
    assertThat(release.problemsOf("AirlockVersion", HR_V1))
        .singleElement()
        .satisfies(p -> assertThat(p).startsWith("AirlockVersion hr-assistant-v1: " + chatProblem));
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "a mapped host|http://acme-db.aisolate.svc:5432/mcp|''",
        "a proxied host|" + PROXIED_TOOL_SERVER_URL + "|''",
        "an unmapped host|https://archive.internal.example:8443/mcp"
            + "|AirlockVersion archive-v1: toolServers[archive].url: the host"
            + " archive.internal.example is not allowed: the admin maps it in platform.egress.hosts"
            + " or proxies it in platform.egress.proxy.domains"
      })
  void givenAConnectorsToolServerHost_whenReleased_thenServedOrHeldBack(
      String host, String url, String problem) {
    // Arrange: archive's connector names the tool server, which its chat version never reaches
    List<Airlock> airlocks = withArchive(archiveServer(url, ARCHIVE_SECRET));

    // Act
    Release release =
        Release.of(
            "hr-acme",
            GLOBAL,
            spaces(),
            airlocks,
            withArchiveVersions("archive"),
            EGRESS,
            CROSS_REGION,
            OTLP,
            BACKEND);

    // Assert: the connector's pod would reach the host, so the admin's map decides; the sentence
    // names the host and never the URL; the airlock and its other version serve
    assertThat(release.serves("AirlockVersion", ARCHIVE_CONNECTOR)).isEqualTo(problem.isEmpty());
    assertThat(release.problemsOf("AirlockVersion", ARCHIVE_CONNECTOR)).isEqualTo(lines(problem));
    assertThat(release.serves("Airlock", ARCHIVE)).isTrue();
    assertThat(release.serves("AirlockVersion", ARCHIVE_CHAT)).isTrue();
    assertThat(release.problemsOf("AirlockVersion", ARCHIVE_CHAT)).isEmpty();
  }

  @Test
  void givenAConnectorNamingAnUnknownToolServer_whenReleased_thenHeldBackWithTheLoadersSentence() {
    // Arrange: archive defines the tool server archive alone; its connector names ledger
    List<Airlock> airlocks = withArchive(archiveServer(PROXIED_TOOL_SERVER_URL, ARCHIVE_SECRET));

    // Act
    Release release =
        Release.of(
            "hr-acme",
            GLOBAL,
            spaces(),
            airlocks,
            withArchiveVersions("ledger"),
            EGRESS,
            CROSS_REGION,
            OTLP,
            BACKEND);

    // Assert: the loader's sentence, attributed to the version; its airlock and sibling serve
    assertThat(release.serves("AirlockVersion", ARCHIVE_CONNECTOR)).isFalse();
    assertThat(release.problemsOf("AirlockVersion", ARCHIVE_CONNECTOR))
        .containsExactly(
            "AirlockVersion-archive-v1.yaml: AirlockVersion archive-v1: spec.connector.toolServer"
                + " ledger is no tool server of this airlock");
    assertThat(release.serves("Airlock", ARCHIVE)).isTrue();
    assertThat(release.serves("AirlockVersion", ARCHIVE_CHAT)).isTrue();
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", " "})
  void givenAConnectorsToolServerWithoutASecretRef_whenReleased_thenHeldBack(String secretRef) {
    // Arrange: the airlock's form sets the name, so the loader takes a tool server without one
    List<Airlock> airlocks = withArchive(archiveServer(PROXIED_TOOL_SERVER_URL, secretRef));

    // Act
    Release release =
        Release.of(
            "hr-acme",
            GLOBAL,
            spaces(),
            airlocks,
            withArchiveVersions("archive"),
            EGRESS,
            CROSS_REGION,
            OTLP,
            BACKEND);

    // Assert: the connector's pod reads the client's secret from that Secret, so it cannot start
    // without its name; the airlock and its other version serve
    assertThat(release.serves("AirlockVersion", ARCHIVE_CONNECTOR)).isFalse();
    assertThat(release.problemsOf("AirlockVersion", ARCHIVE_CONNECTOR))
        .containsExactly("AirlockVersion archive-v1: toolServers[archive].secretRef is required");
    assertThat(release.serves("Airlock", ARCHIVE)).isTrue();
    assertThat(release.serves("AirlockVersion", ARCHIVE_CHAT)).isTrue();
  }

  @Test
  void givenAToolServerNoConnectorNames_whenItsHostIsUnmapped_thenNothingIsTold() {
    // Arrange: archive's connector names the proxied archive; ledger, beside it, is on a host the
    // admin did not map and names no Secret
    List<Airlock> airlocks =
        withArchive(
            archiveServer(PROXIED_TOOL_SERVER_URL, ARCHIVE_SECRET),
            new ToolServer("ledger", "https://ledger.internal.example/mcp", "ledger", null, null));

    // Act
    Release release =
        Release.of(
            "hr-acme",
            GLOBAL,
            spaces(),
            airlocks,
            withArchiveVersions("archive"),
            EGRESS,
            CROSS_REGION,
            OTLP,
            BACKEND);

    // Assert: no pod would reach ledger, so neither its airlock nor any version is told of it
    assertThat(release.serves("Airlock", ARCHIVE)).isTrue();
    assertThat(release.serves("AirlockVersion", ARCHIVE_CONNECTOR)).isTrue();
    assertThat(release.serves("AirlockVersion", ARCHIVE_CHAT)).isTrue();
    assertThat(release.problems()).isEmpty();
  }

  @Test
  void givenAConnectorOnAnInstallWithoutABackend_whenReleased_thenServed() {
    // Arrange
    List<Airlock> airlocks = withArchive(archiveServer(PROXIED_TOOL_SERVER_URL, ARCHIVE_SECRET));

    // Act
    Release release =
        Release.of(
            "hr-acme",
            GLOBAL,
            spaces(),
            airlocks,
            withArchiveVersions("archive"),
            EGRESS,
            CROSS_REGION,
            OTLP,
            false);

    // Assert: a gateway's need of the backend is for its audit lines' whole copy, which a
    // connector does not write
    assertThat(release.serves("AirlockVersion", ARCHIVE_CONNECTOR)).isTrue();
    assertThat(release.problemsOf("AirlockVersion", ARCHIVE_CONNECTOR)).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"llm", "gateway"})
  void givenAConnectorWritingAModelTheGlobalLeftOut_whenReleased_thenHeldBackWithTheLoadersSentence(
      String field) {
    // Arrange: the global granite on a host the admin did not map; archive's connector names it
    // as a chat version's main model, or in a gateway's block
    GlobalDocument global =
        withGlobalLlms(
            List.of(
                new Llm("granite", "ollama", "http://ollama.elsewhere.example:11434", "g"),
                GLOBAL.spec().llms().getLast()));
    Spec connector = connector(ARCHIVE, "v1", "archive", List.of("search_minutes"));
    Spec written =
        new Spec(
            connector.airlock(),
            connector.version(),
            null,
            null,
            field.equals("llm") ? "granite" : null,
            null,
            connector.tools(),
            null,
            List.of(),
            null,
            null,
            field.equals("gateway") ? new Gateway(List.of("granite"), List.of()) : null,
            connector.connector());
    List<AirlockVersion> versions =
        Stream.concat(versions().stream(), Stream.of(version(ARCHIVE_CONNECTOR, written))).toList();

    // Act
    Release release =
        Release.of(
            "hr-acme",
            global,
            spaces(),
            withArchive(archiveServer(PROXIED_TOOL_SERVER_URL, ARCHIVE_SECRET)),
            versions,
            EGRESS,
            CROSS_REGION,
            OTLP,
            BACKEND);

    // Assert: a connector names no model, so it is told what the loader refuses, never of a host
    // its pod would not reach
    assertThat(release.serves("AirlockVersion", ARCHIVE_CONNECTOR)).isFalse();
    assertThat(release.problemsOf("AirlockVersion", ARCHIVE_CONNECTOR))
        .containsExactly(
            "AirlockVersion-archive-v1.yaml: AirlockVersion archive-v1: spec.connector: a"
                + " connector has no "
                + field);
  }

  static Stream<Arguments> unmappedConnectionsBesideAConnector() {
    Llm mistral = new Llm("mistral", "ollama", "http://ollama.elsewhere.example:11434", "mistral");
    DataSource minutes =
        new DataSource(
            "minutes-db",
            "jdbc:postgresql://db.elsewhere.example:5432/minutes",
            "hr-acme-ds-minutes-db-q7r8s9");
    AirlockDocument.Spec archive =
        withToolServers(
            airlockIn("hr-acme"), List.of(archiveServer(PROXIED_TOOL_SERVER_URL, ARCHIVE_SECRET)));
    String model =
        "AirlockVersion archive-v2: llms[mistral].url: " + notAllowed("ollama.elsewhere.example");
    String dataSource =
        "AirlockVersion archive-v2: dataSources[minutes-db].url: "
            + notAllowed("db.elsewhere.example");
    return Stream.of(
        Arguments.of(
            "an airlock model",
            GLOBAL,
            spaces(),
            withArchive(withLlms(archive, List.of(mistral))),
            model),
        Arguments.of(
            "an airlock data source",
            GLOBAL,
            spaces(),
            withArchive(withDataSources(archive, List.of(minutes))),
            dataSource),
        Arguments.of(
            "a space model",
            GLOBAL,
            replaceSpace(s -> withSpaceLlms(s, append(s.llms(), mistral))),
            withArchive(archive),
            model),
        Arguments.of(
            "a space data source",
            GLOBAL,
            replaceSpace(s -> withSpaceDataSources(s, append(s.dataSources(), minutes))),
            withArchive(archive),
            dataSource),
        // A global entry on such a host leaves every catalogue, so no version is told of it
        Arguments.of(
            "a global model",
            withGlobalLlms(append(GLOBAL.spec().llms(), mistral)),
            spaces(),
            withArchive(archive),
            ""),
        Arguments.of(
            "a global data source",
            new GlobalDocument(
                GLOBAL.metadata(),
                new GlobalDocument.Spec(
                    GLOBAL.spec().llms(), append(GLOBAL.spec().dataSources(), minutes))),
            spaces(),
            withArchive(archive),
            ""));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("unmappedConnectionsBesideAConnector")
  void
      givenAConnectorWhoseAirlockSpaceOrGlobalDefineUnmappedModelsOrDataSources_whenReleased_thenServed(
          String change,
          GlobalDocument global,
          List<Space> spaces,
          List<Airlock> airlocks,
          String chatProblem) {
    // Arrange: archive-v1, a connector of the proxied archive, and archive-v2, a chat version that
    // sees and reads what archive, its space or AIsolate defines

    // Act
    Release release =
        Release.of(
            "hr-acme",
            global,
            spaces,
            airlocks,
            withArchiveVersions("archive"),
            EGRESS,
            CROSS_REGION,
            OTLP,
            BACKEND);

    // Assert: the connector's pod is given no model and no data source and reaches neither's host,
    // so it is told of none; the chat version beside it, whose pods are given them, is held back
    assertThat(release.serves("AirlockVersion", ARCHIVE_CONNECTOR)).isTrue();
    assertThat(release.problemsOf("AirlockVersion", ARCHIVE_CONNECTOR)).isEmpty();
    assertThat(release.serves("AirlockVersion", ARCHIVE_CHAT)).isEqualTo(chatProblem.isEmpty());
    assertThat(release.problemsOf("AirlockVersion", ARCHIVE_CHAT)).isEqualTo(lines(chatProblem));
  }

  /** The release's sentence for a host the admin neither maps nor proxies. */
  private static String notAllowed(String host) {
    return "the host "
        + host
        + " is not allowed: the admin maps it in platform.egress.hosts or proxies it in"
        + " platform.egress.proxy.domains";
  }

  private static <T> List<T> append(List<T> list, T last) {
    return Stream.concat(list.stream(), Stream.of(last)).toList();
  }

  /** The fixture airlocks and archive, an airlock of hr-acme as {@code spec} defines it. */
  private static List<Airlock> withArchive(AirlockDocument.Spec spec) {
    return Stream.concat(airlocks().stream(), Stream.of(airlock(ARCHIVE, spec))).toList();
  }

  /**
   * The fixture airlocks and archive, an airlock of hr-acme defining {@code toolServers}, which any
   * calling client may ask.
   */
  private static List<Airlock> withArchive(ToolServer... toolServers) {
    return withArchive(withToolServers(airlockIn("hr-acme"), List.of(toolServers)));
  }

  /**
   * The fixture versions and archive's two: archive-v1, a connector of the tool server {@code
   * toolServer}, and archive-v2, a chat version.
   */
  private static List<AirlockVersion> withArchiveVersions(String toolServer) {
    return Stream.concat(
            versions().stream(),
            Stream.of(
                version(
                    ARCHIVE_CONNECTOR,
                    connector(ARCHIVE, "v1", toolServer, List.of("search_minutes"))),
                version(ARCHIVE_CHAT, chatVersion(ARCHIVE, "v2", List.of("read_minutes")))))
        .toList();
  }

  /** archive's tool server at {@code url}, its client's secret in {@code secretRef}. */
  private static ToolServer archiveServer(String url, String secretRef) {
    return new ToolServer("archive", url, "archive-api", null, secretRef);
  }

  /** The fixture versions and hr-assistant-gw, a gateway of hr-assistant serving {@code models}. */
  private static List<AirlockVersion> withGatewayVersion(List<String> models) {
    return Stream.concat(versions().stream(), Stream.of(version(GW, gateway(HR, "gw", models))))
        .toList();
  }

  /** A Bedrock model's keys are in a Secret, which the loader requires; an Ollama one has none. */
  private static String secretOf(String id) {
    return id.equals("nova") ? "aisolate-llm-nova-p1q2r3" : null;
  }

  /** The problem lines expected, without the blank ones a row leaves out. */
  private static List<String> lines(String... lines) {
    return Stream.of(lines).filter(line -> !line.isEmpty()).toList();
  }

  private static Spec answeringWith(Spec s, String llm) {
    return new Spec(
        s.airlock(),
        s.version(),
        s.description(),
        s.preLLM(),
        llm,
        s.prompt(),
        s.tools(),
        s.postLLM(),
        s.llms(),
        s.jar(),
        s.draft(),
        s.gateway());
  }

  private static GlobalDocument withGlobalLlms(List<Llm> llms) {
    return new GlobalDocument(
        GLOBAL.metadata(), new GlobalDocument.Spec(llms, GLOBAL.spec().dataSources()));
  }

  private static List<Space> replaceSpace(UnaryOperator<SpaceDocument.Spec> change) {
    return List.of(space("hr-acme", change.apply(FIXTURES.spaces().get("hr-acme").spec())));
  }

  private static List<Airlock> replaceAirlock(
      String name, UnaryOperator<AirlockDocument.Spec> change) {
    return airlocks().stream()
        .map(a ->
            a.getMetadata().getName().equals(name) ? airlock(name, change.apply(a.getSpec())) : a)
        .toList();
  }

  private static List<AirlockVersion> replace(String name, UnaryOperator<Spec> change) {
    return versions().stream()
        .map(v ->
            v.getMetadata().getName().equals(name) ? version(name, change.apply(v.getSpec())) : v)
        .toList();
  }

  // Named apart: a local withDataSources would shadow TestResources' for the airlock's
  private static SpaceDocument.Spec withSpaceDataSources(
      SpaceDocument.Spec s, List<DataSource> dataSources) {
    return new SpaceDocument.Spec(
        s.displayName(), s.description(), s.access(), s.llms(), dataSources);
  }

  private static SpaceDocument.Spec withSpaceLlms(SpaceDocument.Spec s, List<Llm> llms) {
    return new SpaceDocument.Spec(
        s.displayName(), s.description(), s.access(), llms, s.dataSources());
  }
}
