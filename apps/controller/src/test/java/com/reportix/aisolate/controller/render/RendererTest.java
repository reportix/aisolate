package com.reportix.aisolate.controller.render;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.AuditIngestToken;
import com.reportix.aisolate.config.AuditText;
import com.reportix.aisolate.config.Borrowed;
import com.reportix.aisolate.config.Configuration;
import com.reportix.aisolate.config.ConfigurationLoader;
import com.reportix.aisolate.config.DiscoveredAirlock;
import com.reportix.aisolate.config.Lent;
import com.reportix.aisolate.config.Llm;
import com.reportix.aisolate.config.Metadata;
import com.reportix.aisolate.config.Names;
import com.reportix.aisolate.config.SpaceDocument;
import com.reportix.aisolate.controller.support.TestResources;
import com.reportix.aisolate.controller.support.TestSettings;
import io.fabric8.kubernetes.api.model.ConfigMap;
import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.ContainerPort;
import io.fabric8.kubernetes.api.model.EnvVar;
import io.fabric8.kubernetes.api.model.EnvVarBuilder;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.IntOrString;
import io.fabric8.kubernetes.api.model.KeyToPathBuilder;
import io.fabric8.kubernetes.api.model.LabelSelector;
import io.fabric8.kubernetes.api.model.LabelSelectorBuilder;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.OwnerReferenceBuilder;
import io.fabric8.kubernetes.api.model.Quantity;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.SecretVolumeSourceBuilder;
import io.fabric8.kubernetes.api.model.Service;
import io.fabric8.kubernetes.api.model.ServicePort;
import io.fabric8.kubernetes.api.model.TolerationBuilder;
import io.fabric8.kubernetes.api.model.Volume;
import io.fabric8.kubernetes.api.model.VolumeMount;
import io.fabric8.kubernetes.api.model.VolumeMountBuilder;
import io.fabric8.kubernetes.api.model.apps.Deployment;
import io.fabric8.kubernetes.api.model.networking.v1.Ingress;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyEgressRule;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyEgressRuleBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyIngressRule;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyIngressRuleBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyPeer;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyPeerBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyPort;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyPortBuilder;
import io.fabric8.kubernetes.client.utils.Serialization;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** The objects of each fixture version, pinned as golden YAML. */
class RendererTest {

  private static final Path DOCUMENTS = Path.of("src/test/resources/documents");
  private static final Configuration RELEASE = TestResources.FIXTURES;
  private static final Path EXPECTED = Path.of("src/test/resources/expected/release.yaml");
  private static final String HR_V1 = "hr-assistant-v1";
  private static final String HR_POD = "hr-acme-hr-assistant-v1-airlock";
  private static final String HR_MCP = "hr-acme-hr-assistant-v1-mcp-server";
  private static final String FF_V1 = "founders-finance-v1";
  private static final String FF_POD = "hr-acme-founders-finance-v1-airlock";
  private static final String CONVERSATIONS = "AISOLATE_CONVERSATIONS_URL";
  private static final String AUDIT_TEXT = "AISOLATE_AUDIT_TEXT";
  private static final String CONVERSATIONS_URL =
      "http://backend.aisolate.svc:8085/v1/conversations";
  private static final String GW = "hr-assistant-gw";
  private static final String GW_POD = "hr-acme-hr-assistant-gw-airlock";
  private static final String NOVA_SECRET = "hr-acme-hr-assistant-llm-nova-d4e5f6";
  private static final String GPT_SECRET = "hr-acme-hr-assistant-llm-gpt-s1t2u3";
  private static final String HR_LENDING = "hr-acme-hr-assistant-v1-lending";

  // hr-assistant's connector: search_minutes of its airlock's tool server minutes, behind the proxy
  private static final String MINUTES = "hr-assistant-minutes";
  private static final String MINUTES_POD = "hr-acme-hr-assistant-minutes-airlock";
  private static final String MINUTES_LENDING = "hr-acme-hr-assistant-minutes-lending";
  private static final String MINUTES_SECRET = "hr-acme-hr-assistant-ts-minutes-m4n5o6";
  private static final String MINUTES_URL = "https://" + TestSettings.PROXIED_HOST + "/mcp";
  private static final AirlockDocument.ToolServer MINUTES_SERVER =
      new AirlockDocument.ToolServer(
          "minutes", MINUTES_URL, "minutes-api", "aisolate-minutes", MINUTES_SECRET);

  // A second connector of hr-assistant, on a tool server of its own
  private static final String ARCHIVE = "hr-assistant-archive";
  private static final String ARCHIVE_POD = "hr-acme-hr-assistant-archive-airlock";
  private static final String ARCHIVE_SECRET = "hr-acme-hr-assistant-ts-archive-k3x9pa";

  /** A tool server's host the admin maps to a peer of its own, no model's or database's. */
  private static final String MAPPED_TOOL_HOST = "tools.internal.example";

  private static final String MAPPED_TOOL_PEER = "10.20.30.40/32:443";

  /** The install with {@link #MAPPED_TOOL_HOST} mapped, the egress proxy on. */
  private static final ControllerProperties MAPPED =
      TestSettings.withEgressHost(
          TestSettings.SETTINGS, MAPPED_TOOL_HOST, Map.of("cidr", "10.20.30.40/32", "port", 443));

  /** The connector's pod variables, in their order, as Decision 3 names them. */
  private static final List<String> CONNECTOR_ENV =
      List.of(
          "AISOLATE_CONNECTOR_TOOL_SERVER",
          "AISOLATE_CONNECTOR_URL",
          "AISOLATE_CONNECTOR_AUDIENCE",
          "AISOLATE_CONNECTOR_CLIENT_ID",
          "AISOLATE_CONNECTOR_CLIENT_SECRET",
          "AISOLATE_CONNECTOR_MAX_ANSWER_BYTES");

  /**
   * The users realm's token endpoint on Keycloak's Service, where the connector's pod reaches it.
   */
  private static final String TOKEN_URI =
      "http://keycloak.aisolate-dev.svc:8080/realms/acme/protocol/openid-connect/token";

  /** A host of the identity provider's that is neither the issuer's nor the JWK set's. */
  private static final String TOKEN_HOST = "sts.example.com";

  // A lending between two teams' spaces: hr-contracts, in hr, lends to workforce-cost, in planning
  private static final String HR = "hr";
  private static final String PLANNING = "planning";
  private static final String LENDER = "hr-contracts";
  private static final String BORROWER = "workforce-cost";
  private static final String LENDER_V1 = "hr-contracts-v1";
  private static final String LENDER_V2 = "hr-contracts-v2";
  private static final String BORROWER_V1 = "workforce-cost-v1";
  private static final String LENDER_POD = "hr-hr-contracts-v2-airlock";
  private static final String BORROWER_POD = "planning-workforce-cost-v1-airlock";
  private static final String BORROWER_MCP = "planning-workforce-cost-v1-mcp-server";
  private static final List<String> LENDER_TOOLS = List.of("read_headcount", "read_vacancies");

  /** A lending's secret as the lending Airlock's reconciler makes one: 43 characters. */
  private static final String SECRET = "q3Rk8Zt0vWm2Lx9Ny4Pb7Hc1Js6Fg5Ud-Ae_Oi3Kw8T";

  private static final String SECRET_SHA256 = LendingSecrets.sha256Hex(SECRET);

  static final Owners OWNERS =
      new Owners(
          Map.of(
              "AirlockVersion/" + HR_V1, owner(HR_V1, "uid-v1"),
              "AirlockVersion/" + FF_V1, owner(FF_V1, "uid-v2"),
              "AirlockVersion/" + GW, owner(GW, "uid-gw"),
              "AirlockVersion/" + MINUTES, owner(MINUTES, "uid-minutes"),
              "AirlockVersion/" + LENDER_V1, owner(LENDER_V1, "uid-lender-v1"),
              "AirlockVersion/" + LENDER_V2, owner(LENDER_V2, "uid-lender-v2"),
              "AirlockVersion/" + BORROWER_V1, owner(BORROWER_V1, "uid-borrower-v1")));

  /** hr's release, hr-contracts lending read_headcount from its v2 to workforce-cost. */
  private static final Configuration LENDER_RELEASE =
      lenderRelease(
          new AirlockDocument.Lending(
              "v2",
              List.of(
                  new AirlockDocument.Borrower(PLANNING, BORROWER, List.of("read_headcount")))));

  /** planning's release, workforce-cost's v1 with a tool of its own beside a borrowed one. */
  private static final Configuration BORROWER_RELEASE =
      borrowerRelease(List.of("estimate_cost", "hr-contracts/read_headcount"));

  private final Renderer renderer = new Renderer(TestSettings.SETTINGS);

  @Test
  void givenFixtureRelease_whenEveryVersionRendered_thenMatchesExpectedYaml() throws IOException {
    // Arrange / Act
    String actual =
        RELEASE.airlockVersions().keySet().stream()
            .flatMap(version -> renderer.render(RELEASE, version, OWNERS).stream())
            .map(Serialization::asYaml)
            .collect(Collectors.joining());

    // Assert
    assertGolden(EXPECTED, actual);
  }

  @Test
  void givenFixtureRelease_whenDiscoveryRendered_thenMatchesExpectedYaml() throws IOException {
    // Arrange / Act
    String actual =
        renderer.renderDiscovery(List.of(RELEASE), List.of(spaceOwner("hr-acme"))).stream()
            .map(Serialization::asYaml)
            .collect(Collectors.joining());

    // Assert
    assertGolden(Path.of("src/test/resources/expected/discovery.yaml"), actual);
  }

  /** The golden file is reviewed by a person; a diff here is a deliberate change or a bug. */
  private static void assertGolden(Path expected, String actual) throws IOException {
    if (!Files.exists(expected)) {
      Files.writeString(expected, actual);
      fail("golden file written to " + expected + ": review it, then run again");
    }
    if (!actual.equals(Files.readString(expected))) {
      Files.writeString(Path.of("build/actual-" + expected.getFileName()), actual);
    }
    assertThat(actual).isEqualTo(Files.readString(expected));
  }

  // Survives beside the golden as a regeneration guard: what names a version stays in place.
  @Test
  void givenVersion_whenRendered_thenItsFourDocumentsItsLabelItsEnvAndItsIngressPathNameIt() {
    // Arrange / Act
    List<HasMetadata> objects = renderer.render(RELEASE, HR_V1, OWNERS);

    // Assert: the Global, its space, its airlock and itself, whole; the pods, Services and
    // Secrets by version; the chat path under the version
    ConfigMap config = of(objects, ConfigMap.class).getFirst();
    assertThat(config.getMetadata().getName()).isEqualTo("hr-acme-hr-assistant-v1-config");
    assertThat(config.getData())
        .containsOnlyKeys(
            "Global-aisolate.yaml",
            "Space-hr-acme.yaml",
            "Airlock-hr-assistant.yaml",
            "AirlockVersion-hr-assistant-v1.yaml");
    assertThat(ConfigurationLoader.parse(config.getData()).airlockVersions().get(HR_V1))
        .isEqualTo(RELEASE.airlockVersions().get(HR_V1));
    assertThat(objects)
        .allSatisfy(o ->
            assertThat(o.getMetadata().getLabels())
                .containsEntry(Renderer.AIRLOCK, "hr-assistant")
                .containsEntry(Renderer.VERSION, "v1"));
    assertThat(names(objects, "Deployment")).containsExactly(HR_POD, HR_MCP);
    assertThat(names(objects, "Secret"))
        .containsExactly(
            "hr-acme-hr-assistant-v1-audit", "hr-acme-hr-assistant-v1-code", HR_LENDING);
    Deployment airlock = findDeployment(objects, HR_POD);
    assertThat(findEnv(airlock, "AISOLATE_AIRLOCK")).isEqualTo("hr-assistant");
    assertThat(findEnv(airlock, "AISOLATE_VERSION")).isEqualTo("v1");
    assertThat(findEnv(airlock, "AISOLATE_TOOL_SERVER_URL"))
        .isEqualTo("http://" + HR_MCP + ":8081/mcp");
    assertThat(of(objects, Ingress.class))
        .singleElement()
        .satisfies(ingress -> {
          var path = ingress.getSpec().getRules().getFirst().getHttp().getPaths().getFirst();
          assertThat(path.getPath())
              .isEqualTo("/v1/spaces/hr-acme/airlocks/hr-assistant/versions/v1/");
          assertThat(path.getBackend().getService().getName()).isEqualTo(HR_POD);
        });
  }

  // Survives beside the golden as a regeneration guard: pods stay restricted and revisioned.
  @Test
  void givenVersion_whenRendered_thenEveryPodIsRestrictedAndCarriesItsRevision() {
    // Arrange / Act
    List<HasMetadata> objects = renderer.render(RELEASE, HR_V1, OWNERS);
    String revision = Renderer.selectServedDocuments(RELEASE, HR_V1).revision();

    // Assert
    for (Deployment deployment : of(objects, Deployment.class)) {
      var pod = deployment.getSpec().getTemplate().getSpec();
      assertThat(pod.getAutomountServiceAccountToken()).isFalse();
      assertThat(pod.getSecurityContext().getRunAsNonRoot()).isTrue();
      assertThat(pod.getSecurityContext().getSeccompProfile().getType())
          .isEqualTo("RuntimeDefault");
      assertThat(pod.getInitContainers()).isEmpty();
      var container = pod.getContainers().getFirst();
      assertThat(container.getSecurityContext().getAllowPrivilegeEscalation()).isFalse();
      assertThat(container.getSecurityContext().getReadOnlyRootFilesystem()).isTrue();
      assertThat(container.getSecurityContext().getCapabilities().getDrop()).containsExactly("ALL");
      assertThat(findEnv(deployment, "AISOLATE_CONFIG_REVISION")).isEqualTo(revision);
      assertThat(deployment.getMetadata().getLabels())
          .containsEntry("aisolate.dev/revision", revision);
    }
  }

  @Test
  void givenAnLlmWithAnApiKeySecret_whenRendered_thenTheAirlockPodAloneReadsTheKeyFromIt() {
    // Arrange: the space's qwen, OpenAI-compatible with its key in a Secret
    SpaceDocument space = RELEASE.spaces().get("hr-acme");
    Llm qwen = space.spec().llms().getFirst();
    Llm compatible =
        new Llm(qwen.id(), "openai", qwen.url() + "/v1", qwen.model(), "hr-acme-llm-qwen-a1b2c3");
    Map<String, SpaceDocument> spaces = new HashMap<>(RELEASE.spaces());
    spaces.put(
        space.name(),
        new SpaceDocument(
            space.metadata(),
            new SpaceDocument.Spec(
                space.spec().displayName(),
                space.spec().description(),
                space.spec().access(),
                List.of(compatible),
                space.spec().dataSources())));
    Configuration release =
        new Configuration(
            RELEASE.revision(),
            RELEASE.global(),
            spaces,
            RELEASE.airlocks(),
            RELEASE.airlockVersions());

    // Act
    List<HasMetadata> objects = renderer.render(release, HR_V1, OWNERS);

    // Assert: qwen is entry 2 after granite and nomic, which carry no key
    Deployment airlock = findDeployment(objects, HR_POD);
    assertThat(findEnv(airlock, "AISOLATE_LLM_2_ID")).isEqualTo("qwen");
    assertThat(findEnv(airlock, "AISOLATE_LLM_2_PROVIDER")).isEqualTo("openai");
    assertThat(findSecretKey(airlock, "AISOLATE_LLM_2_API_KEY"))
        .isEqualTo("hr-acme-llm-qwen-a1b2c3/apiKey");
    assertThat(listEnvNames(airlock))
        .doesNotContain("AISOLATE_LLM_0_API_KEY", "AISOLATE_LLM_1_API_KEY");
    assertThat(listEnvNames(findDeployment(objects, HR_MCP)))
        .noneMatch(name -> name.startsWith("AISOLATE_LLM"));
  }

  @Test
  void givenABedrockLlmWithItsKeysSecret_whenRendered_thenTheAirlockPodAloneReadsBothKeys() {
    // Arrange: the space gains nova, a Bedrock model whose access key is in its Secret
    SpaceDocument space = RELEASE.spaces().get("hr-acme");
    Llm nova =
        new Llm(
            "nova",
            "bedrock",
            "https://" + TestSettings.BEDROCK_HOST,
            "eu.amazon.nova-micro-v1:0",
            "hr-acme-llm-nova-d4e5f6");
    Map<String, SpaceDocument> spaces = new HashMap<>(RELEASE.spaces());
    spaces.put(
        space.name(),
        new SpaceDocument(
            space.metadata(),
            new SpaceDocument.Spec(
                space.spec().displayName(),
                space.spec().description(),
                space.spec().access(),
                Stream.concat(space.spec().llms().stream(), Stream.of(nova)).toList(),
                space.spec().dataSources())));
    Configuration release =
        new Configuration(
            RELEASE.revision(),
            RELEASE.global(),
            spaces,
            RELEASE.airlocks(),
            RELEASE.airlockVersions());

    // Act
    List<HasMetadata> objects = renderer.render(release, HR_V1, OWNERS);

    // Assert: nova is entry 2 after granite and nomic, before qwen; no entry has an API key
    Deployment airlock = findDeployment(objects, HR_POD);
    assertThat(findEnv(airlock, "AISOLATE_LLM_2_ID")).isEqualTo("nova");
    assertThat(findEnv(airlock, "AISOLATE_LLM_2_PROVIDER")).isEqualTo("bedrock");
    assertThat(findSecretKey(airlock, "AISOLATE_LLM_2_ACCESS_KEY_ID"))
        .isEqualTo("hr-acme-llm-nova-d4e5f6/accessKeyId");
    assertThat(findSecretKey(airlock, "AISOLATE_LLM_2_SECRET_ACCESS_KEY"))
        .isEqualTo("hr-acme-llm-nova-d4e5f6/secretAccessKey");
    assertThat(listEnvNames(airlock))
        .noneMatch(name -> name.endsWith("_API_KEY"))
        .filteredOn(name -> name.endsWith("_ACCESS_KEY_ID") || name.endsWith("_SECRET_ACCESS_KEY"))
        .containsExactly("AISOLATE_LLM_2_ACCESS_KEY_ID", "AISOLATE_LLM_2_SECRET_ACCESS_KEY");
    assertThat(listEnvNames(findDeployment(objects, HR_MCP)))
        .noneMatch(name -> name.startsWith("AISOLATE_LLM"));
  }

  @ParameterizedTest
  @CsvSource({"airlock", "mcp-server"})
  void givenVersionWithCode_whenRendered_thenEachOfItsPodsFetchesItWithItsVersionsCodeToken(
      String pod) {
    // Arrange
    AirlockVersionDocument.Jar jar = RELEASE.airlockVersions().get(HR_V1).spec().jar();

    // Act
    List<HasMetadata> objects = renderer.render(RELEASE, HR_V1, OWNERS);

    // Assert: the backend's URL for this version and digest, the token read-only, no code mounted
    String name = "hr-acme-" + HR_V1 + "-" + pod;
    Deployment deployment = findDeployment(objects, name);
    var spec = deployment.getSpec().getTemplate().getSpec();
    assertThat(findEnv(deployment, "AISOLATE_CODE_URL"))
        .isEqualTo(
            "http://backend.aisolate.svc:8085/v1/code/hr-acme/hr-assistant/v1/" + jar.digest());
    assertThat(findEnv(deployment, "AISOLATE_CODE_DIGEST")).isEqualTo(jar.digest());
    assertThat(findEnv(deployment, "AISOLATE_CODE_TOKEN_FILE"))
        .isEqualTo("/var/run/aisolate/code/token");
    assertThat(spec.getContainers().getFirst().getVolumeMounts())
        .anySatisfy(m -> {
          assertThat(m.getName()).isEqualTo("code-token");
          assertThat(m.getMountPath()).isEqualTo("/var/run/aisolate/code");
          assertThat(m.getReadOnly()).isTrue();
        });
    assertThat(secretVolumes(deployment)).contains("hr-acme-hr-assistant-v1-code");
    assertThat(spec.getVolumes())
        .noneMatch(v -> v.getConfigMap() != null && v.getName().equals("plugins"));
    assertThat(listEnvNames(deployment)).noneMatch(n -> n.startsWith("AISOLATE_PLUGIN"));
    assertThat(egressPeers(findPolicy(objects, name)))
        .contains("app=backend:" + Renderer.AUDIT_INGEST_PORT);
    Secret token =
        of(objects, Secret.class).stream()
            .filter(x -> x.getMetadata().getName().equals("hr-acme-hr-assistant-v1-code"))
            .findFirst()
            .orElseThrow();
    assertThat(new String(Base64.getDecoder().decode(token.getData().get("token"))))
        .isEqualTo(AuditIngestToken.ofCode("test-ingest-key", "hr-acme", "hr-assistant", "v1"));
  }

  @Test
  void givenVersionWithCodeAndNoBackend_whenRendered_thenItsPodsCarryTheDigestAlone() {
    // Arrange
    Renderer headless = new Renderer(TestSettings.withoutAuditIngest(TestSettings.SETTINGS));

    // Act
    List<HasMetadata> objects = headless.render(RELEASE, HR_V1, OWNERS);

    // Assert: the pod refuses to start, naming the missing backend; no token, the lending Secret
    // alone
    assertThat(names(objects, "Secret")).containsExactly(HR_LENDING);
    assertThat(of(objects, Deployment.class))
        .allSatisfy(d -> {
          assertThat(findEnv(d, "AISOLATE_CODE_DIGEST")).startsWith("sha256:");
          assertThat(listEnvNames(d))
              .doesNotContain("AISOLATE_CODE_URL", "AISOLATE_CODE_TOKEN_FILE");
          assertThat(secretVolumes(d)).containsExactly(HR_LENDING);
        });
    assertThat(
            egressPeers(findPolicy(objects, HR_MCP))
                .contains("app=backend:" + Renderer.AUDIT_INGEST_PORT))
        .isFalse();
  }

  @ParameterizedTest
  @CsvSource({
    "'', aisolate/airlock:dev, aisolate/tool-server:dev, false",
    "', language: java', aisolate/airlock:dev, aisolate/tool-server:dev, false",
    "', language: python', aisolate/airlock-python:dev, aisolate/tool-server-python:dev, true"
  })
  void givenTheCodesLanguage_whenRendered_thenItsImagePairItsDigestAndItsProxyEnv(
      String language, String airlockImage, String toolServerImage, boolean python)
      throws IOException {
    // Arrange
    Configuration release =
        parse(
            "airlock-versions.yaml",
            y -> y.replaceFirst("(jar: \\{digest: \"sha256:784c[^}]*)\\}", "$1" + language + "}"));
    Renderer withProxy = new Renderer(TestSettings.withProxy(TestSettings.SETTINGS, true));

    // Act
    List<HasMetadata> objects = withProxy.render(release, HR_V1, OWNERS);

    // Assert: the one pod shape on the language's images; Python reads the proxy from its own env
    Deployment airlock = findDeployment(objects, HR_POD);
    Deployment tools = findDeployment(objects, HR_MCP);
    assertThat(airlock.getSpec().getTemplate().getSpec().getContainers().getFirst().getImage())
        .isEqualTo(airlockImage);
    assertThat(tools.getSpec().getTemplate().getSpec().getContainers().getFirst().getImage())
        .isEqualTo(toolServerImage);
    assertThat(List.of(airlock, tools))
        .allSatisfy(d -> {
          assertThat(findEnv(d, "AISOLATE_CODE_DIGEST")).startsWith("sha256:784c");
          assertThat(findEnv(d, "JDK_JAVA_OPTIONS")).isNotNull();
          assertThat(findEnv(d, "HTTPS_PROXY")).isEqualTo(python ? "http://egress:3128" : null);
          if (python) {
            assertThat(List.of(findEnv(d, "NO_PROXY").split(",")))
                .contains("keycloak.localtest.me", "localhost", ".svc", ".cluster.local")
                .doesNotContain(TestSettings.PROXIED_HOST, "*.svc");
          } else {
            assertThat(findEnv(d, "NO_PROXY")).isNull();
          }
        });
  }

  @Test
  void givenVersionWithoutAJar_whenRendered_thenNoPluginVolumeNoPluginEnvNoMcpServer()
      throws IOException {
    // Arrange: founders-finance-v1 as the AIsolate UI saves it, before its first deploy
    Configuration release =
        parse(
            "airlock-versions.yaml", y -> y.replaceAll("\\n  jar: \\{digest: \"sha256:72b8.*", ""));

    // Act
    List<HasMetadata> objects = renderer.render(release, FF_V1, OWNERS);
    Deployment airlock = findDeployment(objects, FF_POD);

    // Assert
    assertThat(airlock.getSpec().getTemplate().getSpec().getVolumes())
        .extracting(Volume::getName)
        .containsExactly("config", "tmp", "audit-token", "audit-buffer", "lending");
    assertThat(listEnvNames(airlock))
        .doesNotContain("AISOLATE_CODE_URL", "AISOLATE_CODE_DIGEST", "AISOLATE_TOOL_SERVER_URL");
    assertThat(names(objects, "Deployment")).containsExactly(FF_POD);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void givenProxySetting_whenRendered_thenBothPodKindsGetTheJvmProxyOptionsOnlyWhenEnabled(
      boolean enabled) {
    // Arrange
    Renderer withProxy = new Renderer(TestSettings.withProxy(TestSettings.SETTINGS, enabled));

    // Act
    List<Deployment> deployments = of(withProxy.render(RELEASE, HR_V1, OWNERS), Deployment.class);

    // Assert: a policy route to the proxy is useless unless the JVM is told to use it
    assertThat(deployments)
        .hasSize(2)
        .allSatisfy(d ->
            assertThat(
                    String.valueOf(findEnv(d, "JDK_JAVA_OPTIONS"))
                        .startsWith("-Dhttps.proxyHost=egress -Dhttps.proxyPort=3128 "))
                .isEqualTo(enabled));
  }

  // Survives beside the golden as a regeneration guard: limits and the tmp cap stay in force.
  @Test
  void givenSettings_whenRendered_thenEveryContainerHasLimitsAndTmpIsCapped() {
    // Arrange / Act
    List<Deployment> deployments = of(renderer.render(RELEASE, HR_V1, OWNERS), Deployment.class);

    // Assert: one version's code or load must not starve the node or fill its disk
    assertThat(deployments)
        .hasSize(2)
        .allSatisfy(d -> {
          var pod = d.getSpec().getTemplate().getSpec();
          assertThat(pod.getContainers())
              .allSatisfy(c ->
                  assertThat(c.getResources().getLimits())
                      .containsKeys("cpu", "memory", "ephemeral-storage"));
          assertThat(pod.getVolumes())
              .filteredOn(v -> v.getName().equals("tmp"))
              .singleElement()
              .satisfies(v ->
                  assertThat(v.getEmptyDir().getSizeLimit())
                      .isEqualTo(new Quantity(Renderer.CODE_TMP_SIZE_LIMIT)));
        });
  }

  @ParameterizedTest
  @CsvSource({"http://tempo.aisolate-monitoring.svc:4318, true", "'', false"})
  void givenOtlpEndpoint_whenRendered_thenBothPodsSendTracesThereOnlyWhenSet(
      String endpoint, boolean set) {
    // Arrange
    Renderer tracing = new Renderer(TestSettings.withOtlpEndpoint(TestSettings.SETTINGS, endpoint));
    String collector = "app=tempo:4318";

    // Act
    List<HasMetadata> objects = tracing.render(RELEASE, HR_V1, OWNERS);

    // Assert: the endpoint as it is (the pod adds /v1/traces), and a route to its host
    assertThat(of(objects, Deployment.class))
        .hasSize(2)
        .allSatisfy(d ->
            assertThat(findEnv(d, "MANAGEMENT_OTLP_TRACING_ENDPOINT"))
                .isEqualTo(set ? endpoint : null));
    assertThat(of(objects, NetworkPolicy.class))
        .hasSize(2)
        .allSatisfy(p -> assertThat(egressPeers(p).contains(collector)).isEqualTo(set));
  }

  @ParameterizedTest
  @CsvSource({"gvisor, gvisor", "'',"})
  void givenRuntimeClass_whenRendered_thenEveryPodKindCarriesIt(String setting, String expected) {
    // Arrange
    Renderer sandboxed =
        new Renderer(TestSettings.withRuntimeClass(TestSettings.SETTINGS, setting));

    // Act
    List<HasMetadata> airlock = sandboxed.render(RELEASE, HR_V1, OWNERS);
    List<HasMetadata> discovery =
        sandboxed.renderDiscovery(List.of(RELEASE), List.of(spaceOwner("hr-acme")));

    // Assert: the airlock pod, its MCP server and the discovery pods alike
    assertThat(
            Stream.concat(
                of(airlock, Deployment.class).stream(), of(discovery, Deployment.class).stream()))
        .hasSize(3)
        .allSatisfy(d ->
            assertThat(d.getSpec().getTemplate().getSpec().getRuntimeClassName())
                .isEqualTo(expected));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void givenScheduling_whenRendered_thenEveryPodKindCarriesItsNodeSelectorAndTolerations(
      boolean set) {
    // Arrange: a tainted node pool, as the chart passes platform.scheduling on; unset: nothing
    Map<String, String> nodeSelector = Map.of("pool", "robot");
    Renderer scheduled =
        new Renderer(
            TestSettings.withScheduling(
                TestSettings.SETTINGS,
                set
                    ? new ControllerProperties.Scheduling(
                        nodeSelector,
                        List.of(
                            new ControllerProperties.Toleration(
                                "pool", "Equal", "robot", "NoSchedule", null)))
                    : null));

    // Act
    List<HasMetadata> airlock = scheduled.render(RELEASE, HR_V1, OWNERS);
    List<HasMetadata> discovery =
        scheduled.renderDiscovery(List.of(RELEASE), List.of(spaceOwner("hr-acme")));

    // Assert: the airlock pod, its MCP server and the discovery pods alike
    assertThat(
            Stream.concat(
                of(airlock, Deployment.class).stream(), of(discovery, Deployment.class).stream()))
        .hasSize(3)
        .allSatisfy(d -> {
          var pod = d.getSpec().getTemplate().getSpec();
          if (set) {
            assertThat(pod.getNodeSelector()).isEqualTo(nodeSelector);
            assertThat(pod.getTolerations())
                .containsExactly(
                    new TolerationBuilder()
                        .withKey("pool")
                        .withOperator("Equal")
                        .withValue("robot")
                        .withEffect("NoSchedule")
                        .build());
          } else {
            assertThat(pod.getNodeSelector()).isNullOrEmpty();
            assertThat(pod.getTolerations()).isNullOrEmpty();
          }
        });
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void givenAuditIngest_whenRendered_thenOnlyTheAirlockPodHoldsItsVersionsTokenAndReachesIt(
      boolean ingest) {
    // Arrange
    Renderer audit =
        new Renderer(
            ingest
                ? TestSettings.SETTINGS
                : TestSettings.withoutAuditIngest(TestSettings.SETTINGS));

    // Act
    List<HasMetadata> objects = audit.render(RELEASE, HR_V1, OWNERS);

    // Assert: the token is this version's alone, and only its airlock pod mounts it
    List<Secret> secrets = of(objects, Secret.class);
    Deployment airlockPod =
        of(objects, Deployment.class).stream()
            .filter(d -> Names.AIRLOCK_ROLE.equals(d.getMetadata().getLabels().get(Renderer.ROLE)))
            .findFirst()
            .orElseThrow();
    Deployment mcpServer =
        of(objects, Deployment.class).stream()
            .filter(d -> d != airlockPod)
            .findFirst()
            .orElseThrow();
    NetworkPolicy airlockPolicy = findPolicy(objects, airlockPod.getMetadata().getName());
    assertThat(egressPeers(airlockPolicy).contains("app=backend:" + Renderer.AUDIT_INGEST_PORT))
        .isEqualTo(ingest);
    assertThat(secretVolumes(mcpServer)).doesNotContain("hr-acme-hr-assistant-v1-audit");
    if (!ingest) {
      assertThat(names(objects, "Secret")).containsExactly(HR_LENDING);
      assertThat(secretVolumes(airlockPod)).containsExactly(HR_LENDING);
      assertThat(findEnv(airlockPod, "AISOLATE_AUDIT_URL")).isNull();
      return;
    }
    Secret token =
        secrets.stream()
            .filter(x -> x.getMetadata().getName().equals("hr-acme-hr-assistant-v1-audit"))
            .findFirst()
            .orElseThrow();
    String expected = AuditIngestToken.of("test-ingest-key", "hr-acme", "hr-assistant", "v1");
    assertThat(new String(Base64.getDecoder().decode(token.getData().get("token"))))
        .isEqualTo(expected);
    assertThat(secretVolumes(airlockPod)).contains(token.getMetadata().getName());
    assertThat(findEnv(airlockPod, "AISOLATE_AUDIT_URL"))
        .isEqualTo("http://backend.aisolate.svc:8085/v1/audit/events");
    assertThat(findEnv(airlockPod, "AISOLATE_AUDIT_FAIL_CLOSED")).isEqualTo("true");
  }

  static Stream<Arguments> installsAndLanguages() {
    ControllerProperties clear = TestSettings.withAuditText(TestSettings.SETTINGS, AuditText.CLEAR);
    return Stream.of("java", "python")
        .flatMap(language ->
            Stream.of(
                arguments(named("sealed, " + language, TestSettings.SETTINGS), language, "sealed"),
                arguments(named("clear, " + language, clear), language, "clear"),
                // Install-wide, yet a pod without an ingest is not told it: it writes clear lines
                // whatever it says
                arguments(
                    named(
                        "clear without an ingest, " + language,
                        TestSettings.withoutAuditIngest(clear)),
                    language,
                    null)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("installsAndLanguages")
  void givenEachMode_whenAnAirlockIsRendered_thenItsPodsAreToldIt(
      ControllerProperties settings, String language, String told) throws IOException {
    // Arrange: the version's code in either language
    Configuration release =
        parse(
            "airlock-versions.yaml",
            y ->
                y.replaceFirst(
                    "(jar: \\{digest: \"sha256:784c[^}]*)\\}", "$1, language: " + language + "}"));
    Renderer install = new Renderer(settings);

    // Act
    List<HasMetadata> objects = install.render(release, HR_V1, OWNERS);
    List<HasMetadata> discovery =
        install.renderDiscovery(List.of(release), List.of(spaceOwner("hr-acme")));

    // Assert: beside the ingest, sealed included, so no pod falls back on a default of its own;
    // the MCP server and the discovery pod write no audit line and are told nothing
    Deployment airlockPod = findDeployment(objects, HR_POD);
    assertThat(airlockPod.getSpec().getTemplate().getSpec().getContainers().getFirst().getImage())
        .isEqualTo(
            language.equals("python") ? "aisolate/airlock-python:dev" : "aisolate/airlock:dev");
    assertThat(findEnvOfEveryContainer(AUDIT_TEXT, objects, discovery))
        .isEqualTo(
            Map.of(
                HR_POD + "/airlock",
                Optional.ofNullable(told),
                HR_MCP + "/tools",
                Optional.empty(),
                Renderer.DISCOVERY + "/discovery",
                Optional.empty()));
    assertThat(findEnv(airlockPod, "AISOLATE_AUDIT_URL") != null).isEqualTo(told != null);
  }

  @ParameterizedTest
  @EnumSource(AuditText.class)
  void givenEachMode_whenAGatewayIsRendered_thenItsPodIsToldItBesideTheIngest(AuditText text) {
    // Arrange: a gateway's pod always has the ingest, which its lines go to
    Renderer install = new Renderer(TestSettings.withAuditText(TestSettings.SETTINGS, text));
    Configuration release = withGateway(RELEASE, List.of("qwen"));

    // Act
    List<HasMetadata> objects = install.render(release, GW, OWNERS);

    // Assert: told as an airlock pod is, so it seals or writes in clear as the install does
    Deployment gateway = findDeployment(objects, GW_POD);
    assertThat(findEnv(gateway, AUDIT_TEXT)).isEqualTo(text.json());
    assertThat(findEnv(gateway, "AISOLATE_AUDIT_URL")).isNotBlank();
  }

  @ParameterizedTest
  @CsvSource({"java, aisolate/airlock:dev", "python, aisolate/airlock-python:dev"})
  void givenConversationsUrlAndAuditIngest_whenRendered_thenOnlyTheAirlockContainerIsToldIt(
      String language, String airlockImage) throws IOException {
    // Arrange: the chart's default install, the version's code in either language
    Configuration release =
        parse(
            "airlock-versions.yaml",
            y ->
                y.replaceFirst(
                    "(jar: \\{digest: \"sha256:784c[^}]*)\\}", "$1, language: " + language + "}"));

    // Act
    List<HasMetadata> objects = renderer.render(release, HR_V1, OWNERS);
    List<HasMetadata> discovery =
        renderer.renderDiscovery(List.of(release), List.of(spaceOwner("hr-acme")));

    // Assert: the URL as the chart wrote it, the pod adds /open and /exchanges; the MCP server
    // and the discovery pods hold no ingest token to call it with
    assertThat(
            findDeployment(objects, HR_POD)
                .getSpec()
                .getTemplate()
                .getSpec()
                .getContainers()
                .getFirst()
                .getImage())
        .isEqualTo(airlockImage);
    assertThat(findConversationsUrls(objects, discovery))
        .isEqualTo(
            Map.of(
                HR_POD + "/airlock",
                Optional.of(CONVERSATIONS_URL),
                HR_MCP + "/tools",
                Optional.empty(),
                Renderer.DISCOVERY + "/discovery",
                Optional.empty()));
  }

  static Stream<Arguments> installsWithoutConversationsAtTheBackend() {
    ControllerProperties headless = TestSettings.withoutAuditIngest(TestSettings.SETTINGS);
    return Stream.of(
        Arguments.of("headless", headless),
        Arguments.of(
            "a URL without the audit ingest",
            TestSettings.withConversations(
                headless, new ControllerProperties.Conversations(CONVERSATIONS_URL))),
        Arguments.of(
            "the audit ingest and no conversations setting",
            TestSettings.withConversations(TestSettings.SETTINGS, null)),
        Arguments.of(
            "the audit ingest and no URL",
            TestSettings.withConversations(
                TestSettings.SETTINGS, new ControllerProperties.Conversations(null))),
        Arguments.of(
            "the audit ingest and a blank URL",
            TestSettings.withConversations(
                TestSettings.SETTINGS, new ControllerProperties.Conversations(" "))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("installsWithoutConversationsAtTheBackend")
  void givenNoConversationsUrlOrNoAuditIngest_whenRendered_thenNoContainerIsToldOne(
      String install, ControllerProperties settings) {
    // Arrange: without the audit ingest no ingest token is mounted, and a pod given the URL
    // without one refuses to start
    Renderer without = new Renderer(settings);

    // Act
    List<HasMetadata> objects = without.render(RELEASE, HR_V1, OWNERS);
    List<HasMetadata> discovery =
        without.renderDiscovery(List.of(RELEASE), List.of(spaceOwner("hr-acme")));

    // Assert: an airlock that keeps conversations keeps them in its pod's memory
    assertThat(findConversationsUrls(objects, discovery))
        .isEqualTo(
            Map.of(
                HR_POD + "/airlock",
                Optional.empty(),
                HR_MCP + "/tools",
                Optional.empty(),
                Renderer.DISCOVERY + "/discovery",
                Optional.empty()));
  }

  @Test
  void givenConversationsUrl_whenRendered_thenTheNetworkPoliciesAreThoseWithoutIt() {
    // Arrange
    Renderer without = new Renderer(TestSettings.withConversations(TestSettings.SETTINGS, null));

    // Act
    List<HasMetadata> objects = renderer.render(RELEASE, HR_V1, OWNERS);
    List<NetworkPolicy> before = of(without.render(RELEASE, HR_V1, OWNERS), NetworkPolicy.class);

    // Assert: the conversations are on the backend's ingest port, already the airlock pod's egress
    // for its audit lines
    assertThat(findEnv(findDeployment(objects, HR_POD), CONVERSATIONS))
        .isEqualTo(CONVERSATIONS_URL);
    assertThat(of(objects, NetworkPolicy.class)).hasSize(2).isEqualTo(before);
    assertThat(egressPeers(findPolicy(objects, HR_POD)))
        .contains("app=backend:" + Renderer.AUDIT_INGEST_PORT);
  }

  @Test
  void givenGateway_whenRendered_thenItsAirlockPodHoldsItsModelsAloneInIdOrderAndNoOtherSecret() {
    // Arrange: written qwen then nova; its airlock also sees granite, gpt (an API key in its
    // Secret) and nomic, and reads three data sources with their logins
    Configuration release = withGateway(withCatalogue(RELEASE), List.of("qwen", "nova"));

    // Act
    List<HasMetadata> objects = renderer.render(release, GW, OWNERS);
    List<HasMetadata> sibling = renderer.render(release, HR_V1, OWNERS);

    // Assert: nova then qwen, nova's keys from its Secret; no main model; every Secret the pod
    // reads is nova's or its own audit token's, while the chat version beside it reads gpt's key
    Deployment gateway = findDeployment(objects, GW_POD);
    assertThat(listEnvNames(gateway))
        .filteredOn(name -> name.startsWith("AISOLATE_LLM"))
        .containsExactly(
            "AISOLATE_LLM_0_ID",
            "AISOLATE_LLM_0_PROVIDER",
            "AISOLATE_LLM_0_URL",
            "AISOLATE_LLM_0_MODEL",
            "AISOLATE_LLM_0_ACCESS_KEY_ID",
            "AISOLATE_LLM_0_SECRET_ACCESS_KEY",
            "AISOLATE_LLM_1_ID",
            "AISOLATE_LLM_1_PROVIDER",
            "AISOLATE_LLM_1_URL",
            "AISOLATE_LLM_1_MODEL");
    assertThat(findEnv(gateway, "AISOLATE_LLM_0_ID")).isEqualTo("nova");
    assertThat(findEnv(gateway, "AISOLATE_LLM_0_PROVIDER")).isEqualTo("bedrock");
    assertThat(findEnv(gateway, "AISOLATE_LLM_1_ID")).isEqualTo("qwen");
    assertThat(listSecretKeys(gateway))
        .containsExactly(NOVA_SECRET + "/accessKeyId", NOVA_SECRET + "/secretAccessKey");
    assertThat(secretVolumes(gateway)).containsExactly("hr-acme-hr-assistant-gw-audit");
    assertThat(listEnvNames(gateway)).noneMatch(name -> name.startsWith("AISOLATE_DATASOURCE_"));
    assertThat(listSecretKeys(findDeployment(sibling, HR_POD)))
        .contains(GPT_SECRET + "/apiKey", NOVA_SECRET + "/accessKeyId");
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource({"qwen;nova, ''", "nomic;nova, 192.168.49.1/32:11434"})
  void givenGatewayModels_whenRendered_thenItsEgressReachesTheirHostsAndNoOtherModelOrDatabase(
      String models, String modelPeer) {
    // Arrange: qwen and nova behind the egress proxy, nomic on a host the admin maps to a peer
    Configuration release = withGateway(withCatalogue(RELEASE), List.of(models.split(";")));

    // Act
    List<HasMetadata> objects = renderer.render(release, GW, OWNERS);
    List<HasMetadata> sibling = renderer.render(release, HR_V1, OWNERS);

    // Assert: the cluster's DNS, the trace collector, the backend's ingest, the identity provider
    // and the proxy, plus the named models' peers; the chat version beside it reaches nomic's
    // host and the database
    List<String> expected =
        new ArrayList<>(
            List.of(
                "k8s-app=kube-dns:53",
                "app=tempo:4318",
                "app=backend:" + Renderer.AUDIT_INGEST_PORT,
                "app=keycloak:8080",
                "aisolate.dev/role=egress-proxy:3128"));
    if (!modelPeer.isEmpty()) {
      expected.add(modelPeer);
    }
    assertThat(egressPeers(findPolicy(objects, GW_POD)))
        .containsExactlyInAnyOrderElementsOf(expected);
    assertThat(egressPeers(findPolicy(sibling, HR_POD)))
        .contains("192.168.49.1/32:11434", "app=acme-db:5432");
  }

  static Stream<Arguments> gatewaySettings() {
    return Stream.of(
        Arguments.of("absent: the defaults", null, "1048576", "1048576", "268435456", "402653184"),
        Arguments.of(
            "set",
            new ControllerProperties.Gateway(2048, 4096, 1000),
            "2048",
            "4096",
            "1000",
            "8389608"),
        Arguments.of(
            "the buffer at the chart's floor",
            new ControllerProperties.Gateway(1048576L, null, 1048576L),
            "1048576",
            "1048576",
            "1048576",
            "12757856"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("gatewaySettings")
  void givenGatewaySettings_whenAGatewayRendered_thenItsPodGetsTheLimitsAndALargerAuditBuffer(
      String setting,
      ControllerProperties.Gateway gateway,
      String maxRequestBytes,
      String maxAnswerBytes,
      String auditBufferBytes,
      String sizeLimit) {
    // Arrange
    Renderer limited = new Renderer(TestSettings.withGateway(TestSettings.SETTINGS, gateway));
    Configuration release = withGateway(RELEASE, List.of("qwen"));

    // Act
    Deployment pod = findDeployment(limited.render(release, GW, OWNERS), GW_POD);
    Deployment chat = findDeployment(limited.render(release, HR_V1, OWNERS), HR_POD);

    // Assert: plain numbers of bytes; the buffer's volume its bound and room beyond for what
    // admitted calls still write (ControllerPropertiesTest); a chat version's 96Mi stays as it was
    assertThat(findEnv(pod, "AISOLATE_GATEWAY_MAX_REQUEST_BYTES")).isEqualTo(maxRequestBytes);
    assertThat(findEnv(pod, "AISOLATE_GATEWAY_MAX_ANSWER_BYTES")).isEqualTo(maxAnswerBytes);
    assertThat(findEnv(pod, "AISOLATE_AUDIT_BUFFER_MAX")).isEqualTo(auditBufferBytes);
    assertThat(findVolume(pod, "audit-buffer").getEmptyDir().getSizeLimit()).hasToString(sizeLimit);
    assertThat(listEnvNames(chat))
        .doesNotContain(
            "AISOLATE_GATEWAY_MAX_REQUEST_BYTES",
            "AISOLATE_GATEWAY_MAX_ANSWER_BYTES",
            "AISOLATE_AUDIT_BUFFER_MAX");
    assertThat(findVolume(chat, "audit-buffer").getEmptyDir().getSizeLimit())
        .hasToString(Renderer.AUDIT_BUFFER_SIZE_LIMIT);
  }

  @Test
  void givenGateway_whenRendered_thenOneJavaAirlockPodWithNoMcpServerNoCodeAndNoConversations() {
    // Arrange: the install keeps conversations at the backend, as the chat version beside it shows
    Configuration release = withGateway(RELEASE, List.of("qwen"));

    // Act
    List<HasMetadata> objects = renderer.render(release, GW, OWNERS);
    List<HasMetadata> sibling = renderer.render(release, HR_V1, OWNERS);

    // Assert: a gateway keeps no conversations and runs no code or tool
    assertThat(names(objects, "Deployment")).containsExactly(GW_POD);
    assertThat(names(objects, "NetworkPolicy")).containsExactly(GW_POD);
    assertThat(names(objects, "Service")).containsExactly(GW_POD);
    assertThat(names(objects, "Secret")).containsExactly("hr-acme-hr-assistant-gw-audit");
    Deployment gateway = findDeployment(objects, GW_POD);
    assertThat(gateway.getSpec().getTemplate().getSpec().getContainers().getFirst().getImage())
        .isEqualTo(TestSettings.SETTINGS.images().airlock());
    assertThat(listEnvNames(gateway))
        .doesNotContain(
            "AISOLATE_TOOL_SERVER_URL",
            "AISOLATE_CODE_URL",
            "AISOLATE_CODE_DIGEST",
            "AISOLATE_CODE_TOKEN_FILE",
            "AISOLATE_LLM");
    assertThat(findConversationsUrls(objects, sibling))
        .isEqualTo(
            Map.of(
                GW_POD + "/airlock",
                Optional.empty(),
                HR_POD + "/airlock",
                Optional.of(CONVERSATIONS_URL),
                HR_MCP + "/tools",
                Optional.empty()));
  }

  @ParameterizedTest(name = "maxRequestBytes {0}")
  @CsvSource(
      value = {"null, 2097152", "2048, 4096"},
      nullValues = "null")
  void givenGatewayMaxRequestBytes_whenRendered_thenItsIngressLetsTwiceThatThroughAndAChatsNone(
      Long maxRequestBytes, String bodySize) {
    // Arrange: the default, or a configured limit
    Renderer limited =
        new Renderer(
            TestSettings.withGateway(
                TestSettings.SETTINGS,
                new ControllerProperties.Gateway(maxRequestBytes, null, null)));
    Configuration release = withGateway(RELEASE, List.of("qwen"));

    // Act
    Ingress gateway = of(limited.render(release, GW, OWNERS), Ingress.class).getFirst();
    Ingress chat = of(limited.render(release, HR_V1, OWNERS), Ingress.class).getFirst();

    // Assert: up to twice the limit the pod refuses with its own 413 and refusal line; beyond it
    // the ingress-controller's 413 answers, no line and no model reached. A chat version's stays
    // under the controller's default.
    assertThat(gateway.getMetadata().getAnnotations())
        .containsExactly(
            Map.entry("nginx.ingress.kubernetes.io/proxy-body-size", bodySize),
            Map.entry("nginx.ingress.kubernetes.io/proxy-buffering", "off"),
            Map.entry("nginx.ingress.kubernetes.io/proxy-read-timeout", "600"));
    assertThat(chat.getMetadata().getAnnotations())
        .containsExactly(
            Map.entry("nginx.ingress.kubernetes.io/proxy-buffering", "off"),
            Map.entry("nginx.ingress.kubernetes.io/proxy-read-timeout", "600"));
  }

  static Stream<Arguments> changesBesideTheChatVersions() {
    return Stream.of(
        Arguments.of(
            "the gateway settings",
            TestSettings.withGateway(
                TestSettings.SETTINGS, new ControllerProperties.Gateway(2048, 4096, 1000)),
            RELEASE),
        Arguments.of(
            "a gateway added to their airlock",
            TestSettings.SETTINGS,
            withGateway(RELEASE, List.of("qwen"))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("changesBesideTheChatVersions")
  void givenAGatewayChangeBeside_whenTheChatVersionsRendered_thenTheirObjectsAreAsBefore(
      String change, ControllerProperties settings, Configuration release) {
    // Arrange
    Renderer changed = new Renderer(settings);

    // Act
    String before = renderYaml(renderer, RELEASE, HR_V1, FF_V1);
    String after = renderYaml(changed, release, HR_V1, FF_V1);

    // Assert: byte for byte, so no chat pod restarts
    assertThat(after).isEqualTo(before);
  }

  private static String renderYaml(Renderer renderer, Configuration release, String... versions) {
    return Stream.of(versions)
        .flatMap(version -> renderer.render(release, version, OWNERS).stream())
        .map(Serialization::asYaml)
        .collect(Collectors.joining());
  }

  /**
   * The release with hr-assistant's catalogue grown by nova, a Bedrock model whose keys are in its
   * Secret, and gpt, an OpenAI-compatible model whose API key is in its own: both behind the egress
   * proxy.
   */
  private static Configuration withCatalogue(Configuration release) {
    AirlockDocument hr = release.airlocks().get("hr-assistant");
    List<Llm> llms =
        Stream.concat(
                hr.spec().llms().stream(),
                Stream.of(
                    new Llm(
                        "nova",
                        "bedrock",
                        "https://" + TestSettings.BEDROCK_HOST,
                        "eu.amazon.nova-micro-v1:0",
                        NOVA_SECRET),
                    new Llm(
                        "gpt",
                        "openai",
                        "https://" + TestSettings.PROXIED_HOST + "/v1",
                        "gpt-oss-20b",
                        GPT_SECRET)))
            .toList();
    Map<String, AirlockDocument> airlocks = new LinkedHashMap<>(release.airlocks());
    airlocks.put(
        hr.name(), new AirlockDocument(hr.metadata(), TestResources.withLlms(hr.spec(), llms)));
    return new Configuration(
        release.revision(),
        release.global(),
        release.spaces(),
        airlocks,
        release.airlockVersions());
  }

  /** The release with hr-assistant-gw, a gateway of hr-assistant serving {@code models}. */
  private static Configuration withGateway(Configuration release, List<String> models) {
    Map<String, AirlockVersionDocument> versions = new LinkedHashMap<>(release.airlockVersions());
    versions.put(
        GW,
        new AirlockVersionDocument(
            new Metadata(GW), TestResources.gateway("hr-assistant", "gw", models)));
    return new Configuration(
        release.revision(), release.global(), release.spaces(), release.airlocks(), versions);
  }

  @Test
  void givenAToolCallLimitAndReplicas_whenRendered_thenEveryChatVersionsAirlockPodIsToldBoth()
      throws IOException {
    // Arrange: hr-assistant names tool callers, founders-finance none; neither the default limit
    // nor one pod, so a value taken from anywhere but the settings shows
    Configuration release = parseWithToolCallers();
    Renderer limited = new Renderer(TestSettings.withToolCallLimit(TestSettings.SETTINGS, 12, 3));

    // Act
    List<HasMetadata> hr = limited.render(release, HR_V1, OWNERS);
    List<HasMetadata> ff = limited.render(release, FF_V1, OWNERS);
    List<HasMetadata> discovery =
        limited.renderDiscovery(List.of(release), List.of(spaceOwner("hr-acme")));
    List<HasMetadata> closed = limited.render(RELEASE, HR_V1, OWNERS);

    // Assert: the install's figure and how many pods share it, as each pod keeps no count with its
    // siblings; on the airlock pod of every chat version, door or none, since each serves the
    // lending entry, whose limit is the person's
    List<String> both = List.of("AISOLATE_TOOLS_CALLS_PER_MINUTE=12", "AISOLATE_TOOLS_PODS=3");
    assertThat(findToolsEnv(hr, ff, discovery))
        .isEqualTo(
            Map.of(
                HR_POD + "/airlock",
                both,
                HR_MCP + "/tools",
                List.of(),
                FF_POD + "/airlock",
                both,
                Renderer.DISCOVERY + "/discovery",
                List.of()));
    assertThat(findDeployment(hr, HR_POD).getSpec().getReplicas()).isEqualTo(3);
    assertThat(findToolsEnv(closed))
        .isEqualTo(Map.of(HR_POD + "/airlock", both, HR_MCP + "/tools", List.of()));
    // A door's pod writes lines as any airlock pod with an ingest does: it is told the mode too
    assertThat(findEnv(findDeployment(hr, HR_POD), AUDIT_TEXT)).isEqualTo("sealed");
  }

  @Test
  void givenAGatewayOfAnAirlockWithToolCallers_whenRendered_thenItsPodIsToldNoDoor()
      throws IOException {
    // Arrange: hr-assistant names tool callers; its gateway runs no tool and no MCP server
    Configuration release = withGateway(parseWithToolCallers(), List.of("qwen"));
    Renderer limited = new Renderer(TestSettings.withToolCallLimit(TestSettings.SETTINGS, 12, 3));

    // Act
    List<HasMetadata> gateway = limited.render(release, GW, OWNERS);
    List<HasMetadata> chat = limited.render(release, HR_V1, OWNERS);

    // Assert: the chat version's pod is told the person's limit, the gateway's nothing of it
    assertThat(findToolsEnv(gateway)).containsEntry(GW_POD + "/airlock", List.of());
    assertThat(findToolsEnv(chat).get(HR_POD + "/airlock"))
        .containsExactly("AISOLATE_TOOLS_CALLS_PER_MINUTE=12", "AISOLATE_TOOLS_PODS=3");
  }

  @Test
  void
      givenAirlockWithoutToolCallers_whenTheLimitAndTheReplicasChange_thenItsAirlockPodTemplateChangesByTheTwoFiguresAlone() {
    // Arrange: the airlock Deployments are Recreate, so a template change stops every pod of the
    // version before its replacements start
    Renderer limited = new Renderer(TestSettings.withToolCallLimit(TestSettings.SETTINGS, 12, 3));

    // Act
    List<HasMetadata> before = renderer.render(RELEASE, HR_V1, OWNERS);
    List<HasMetadata> after = limited.render(RELEASE, HR_V1, OWNERS);

    // Assert: its lending entry limits a person by the install's figures, so a version without a
    // door restarts too, told the two new figures and nothing else; its MCP server stays
    assertThat(findToolsEnv(before).get(HR_POD + "/airlock"))
        .containsExactly("AISOLATE_TOOLS_CALLS_PER_MINUTE=30", "AISOLATE_TOOLS_PODS=1");
    assertThat(findToolsEnv(after).get(HR_POD + "/airlock"))
        .containsExactly("AISOLATE_TOOLS_CALLS_PER_MINUTE=12", "AISOLATE_TOOLS_PODS=3");
    Stream.of(before, after)
        .flatMap(objects -> of(objects, Deployment.class).stream())
        .flatMap(d -> d.getSpec().getTemplate().getSpec().getContainers().stream())
        .forEach(c -> c.getEnv().removeIf(e -> e.getName().startsWith("AISOLATE_TOOLS_")));
    assertThat(of(after, Deployment.class))
        .extracting(d -> d.getSpec().getTemplate())
        .isEqualTo(
            of(before, Deployment.class).stream().map(d -> d.getSpec().getTemplate()).toList());
    assertThat(findDeployment(after, HR_POD).getSpec().getReplicas()).isEqualTo(3);
  }

  @Test
  void givenAirlockWithToolCallers_whenRendered_thenItsPoliciesAndIngressAreThoseWithoutThem()
      throws IOException {
    // Arrange: hr-assistant opens its door to two tool callers
    Configuration release = parseWithToolCallers();

    // Act
    List<HasMetadata> door = renderer.render(release, HR_V1, OWNERS);
    List<HasMetadata> before = renderer.render(RELEASE, HR_V1, OWNERS);

    // Assert: the door is a path of the airlock pod, so the MCP server stays reached from that
    // pod alone, on its port, and by the scraper on the management port
    assertThat(release.accessOf("hr-assistant").toolCallers())
        .containsExactly("agents", "reporting");
    NetworkPolicy mcpServer = findPolicy(door, HR_MCP);
    assertThat(ingressPeers(mcpServer))
        .containsExactly(
            "{aisolate.dev/airlock=hr-assistant,aisolate.dev/role=airlock,aisolate.dev/version=v1}"
                + ":8081",
            "{}/{aisolate.dev/scraper=true}:" + Renderer.MANAGEMENT_PORT);
    assertThat(of(door, NetworkPolicy.class))
        .extracting(NetworkPolicy::getSpec)
        .isEqualTo(of(before, NetworkPolicy.class).stream().map(NetworkPolicy::getSpec).toList());
    // The version's Prefix path already routes .../versions/v1/mcp to the airlock pod
    assertThat(of(door, Ingress.class))
        .extracting(Ingress::getSpec)
        .isEqualTo(of(before, Ingress.class).stream().map(Ingress::getSpec).toList());
    assertThat(
            of(door, Ingress.class).getFirst().getSpec().getRules().getFirst().getHttp().getPaths())
        .singleElement()
        .satisfies(path -> {
          assertThat(path.getPathType()).isEqualTo("Prefix");
          assertThat(path.getPath())
              .isEqualTo("/v1/spaces/hr-acme/airlocks/hr-assistant/versions/v1/");
        });
  }

  @Test
  void
      givenAChatVersion_whenRendered_thenBothPodsMountItsLendingSecretAndItsAirlockPodNamesThePort() {
    // Arrange / Act: nothing lent, so the template is what every lending will leave it
    List<HasMetadata> objects = renderer.render(RELEASE, HR_V1, OWNERS);

    // Assert: the Secret whole, read-only and with no subPath, which the kubelet never refreshes;
    // the MCP server given what the version lends alone, never a secret its airlock borrows
    Deployment airlock = findDeployment(objects, HR_POD);
    Deployment tools = findDeployment(objects, HR_MCP);
    assertThat(findVolume(airlock, "lending").getSecret())
        .isEqualTo(new SecretVolumeSourceBuilder().withSecretName(HR_LENDING).build());
    assertThat(findVolume(tools, "lending").getSecret())
        .isEqualTo(
            new SecretVolumeSourceBuilder()
                .withSecretName(HR_LENDING)
                .withItems(
                    new KeyToPathBuilder().withKey("lent.json").withPath("lent.json").build())
                .build());
    assertThat(List.of(airlock, tools))
        .allSatisfy(d -> {
          assertThat(findMount(d, "lending"))
              .isEqualTo(
                  new VolumeMountBuilder()
                      .withName("lending")
                      .withMountPath("/var/run/aisolate/lending")
                      .withReadOnly(true)
                      .build());
          assertThat(findMount(d, "lending").getSubPath()).isNull();
          assertThat(findEnv(d, "AISOLATE_LENDING_DIR")).isEqualTo("/var/run/aisolate/lending");
        });
    assertThat(container(airlock).getPorts())
        .extracting(ContainerPort::getName, ContainerPort::getContainerPort)
        .containsExactly(tuple("http", 8080), tuple("lending", 8082), tuple("management", 9464));
    assertThat(container(tools).getPorts())
        .extracting(ContainerPort::getName)
        .containsExactly("http", "management");
    assertThat(findService(objects, HR_POD).getSpec().getPorts())
        .extracting(ServicePort::getName, ServicePort::getPort, p -> p.getTargetPort().getIntVal())
        .containsExactly(tuple("http", 8080, 8080), tuple("lending", 8082, 8082));
    assertThat(findService(objects, HR_MCP).getSpec().getPorts())
        .extracting(ServicePort::getPort)
        .containsExactly(8081);
    // Nothing outside the cluster reaches the lending port
    assertThat(of(objects, Ingress.class))
        .singleElement()
        .satisfies(ingress ->
            assertThat(ingress.getSpec().getRules())
                .flatExtracting(rule -> rule.getHttp().getPaths())
                .extracting(path -> path.getBackend().getService().getPort().getNumber())
                .containsExactly(8080));
  }

  @Test
  void givenNoLending_whenRendered_thenTheSecretHoldsTwoEmptyListsAndNoPolicyNames8082() {
    // Arrange / Act
    List<HasMetadata> objects = renderer.render(RELEASE, HR_V1, OWNERS);

    // Assert: both files there before any lending, so a lending only rewrites them; labelled as the
    // audit Secret, with no revision and not the role a lending's own Secret carries; written
    // before the policies, as the pods mounting it need it to start
    Secret lending = findSecret(objects, HR_LENDING);
    assertThat(lending.getType()).isEqualTo("Opaque");
    assertThat(lending.getMetadata().getLabels())
        .isEqualTo(findSecret(objects, "hr-acme-hr-assistant-v1-audit").getMetadata().getLabels())
        .doesNotContainKey(Renderer.REVISION)
        .doesNotContainEntry(Renderer.ROLE, LendingSecrets.ROLE_LENDING);
    assertThat(lending.getMetadata().getOwnerReferences())
        .containsExactly(OWNERS.of("AirlockVersion", HR_V1).orElseThrow());
    assertThat(lending.getData()).containsOnlyKeys("lent.json", "borrowed.json");
    assertThat(readFile(lending, "lent.json")).isEqualTo("{\"to\":[]}");
    assertThat(readFile(lending, "borrowed.json")).isEqualTo("{\"from\":[]}");
    assertThat(objects.indexOf(lending))
        .isLessThan(objects.indexOf(of(objects, NetworkPolicy.class).getFirst()));
    assertThat(of(objects, NetworkPolicy.class))
        .hasSize(2)
        .allSatisfy(policy -> assertThat(listPolicyPorts(policy)).doesNotContain(8082));
  }

  static Stream<Arguments> viewsOfAGateway() {
    return Stream.of(
        arguments(named("nothing lent", LendingView.NONE)),
        arguments(
            named(
                "a lending to its airlock, and one by it",
                new LendingView(
                    List.of(
                        new LendingView.Lent(
                            PLANNING, BORROWER, List.of("read_records"), SECRET_SHA256)),
                    List.of(
                        new LendingView.Borrowed(
                            HR,
                            LENDER,
                            "v2",
                            Borrowed.AIRLOCK,
                            SECRET,
                            List.of("read_headcount")))))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("viewsOfAGateway")
  void givenAGateway_whenRendered_thenNoLendingSecretVolumeVariablePortOrRule(LendingView view) {
    // Arrange: a gateway runs no tool, so it neither lends one nor calls a borrowed one
    Configuration release = withGateway(RELEASE, List.of("qwen"));

    // Act
    List<HasMetadata> objects = renderer.render(release, GW, OWNERS, view);

    // Assert: the path stays closed to it, though a lending's ingress rule names its airlock
    assertThat(objects).isEqualTo(renderer.render(release, GW, OWNERS));
    assertThat(names(objects, "Secret")).containsExactly("hr-acme-hr-assistant-gw-audit");
    Deployment gateway = findDeployment(objects, GW_POD);
    assertThat(gateway.getSpec().getTemplate().getSpec().getVolumes())
        .extracting(Volume::getName)
        .doesNotContain("lending");
    assertThat(container(gateway).getVolumeMounts())
        .extracting(VolumeMount::getName)
        .doesNotContain("lending");
    assertThat(listEnvNames(gateway)).doesNotContain("AISOLATE_LENDING_DIR");
    assertThat(container(gateway).getPorts())
        .extracting(ContainerPort::getName)
        .containsExactly("http", "management");
    assertThat(findService(objects, GW_POD).getSpec().getPorts())
        .extracting(ServicePort::getPort)
        .containsExactly(8080);
    assertThat(listPolicyPorts(findPolicy(objects, GW_POD))).doesNotContain(8082);
  }

  @Test
  void
      givenAVersionThatLends_whenRendered_thenItsFileHoldsTheHashAndItsPolicyAdmitsTheBorrowersAirlockPodsOn8082Alone() {
    // Arrange: hr-contracts' v2 lends read_headcount to workforce-cost
    LendingView view = lends("read_headcount");

    // Act
    List<HasMetadata> objects = renderer.render(LENDER_RELEASE, LENDER_V2, OWNERS, view);
    List<HasMetadata> none = renderer.render(LENDER_RELEASE, LENDER_V2, OWNERS);

    // Assert: workforce-cost's airlock pods, of any of its versions, on the lending port alone; a
    // pod selector alone as the peer, which reaches no other namespace
    NetworkPolicy policy = findPolicy(objects, LENDER_POD);
    NetworkPolicy before = findPolicy(none, LENDER_POD);
    assertThat(ingressPeers(before)).hasSize(2);
    assertThat(ingressPeers(policy))
        .containsExactlyElementsOf(
            Stream.concat(
                    ingressPeers(before).stream(),
                    Stream.of(
                        "{aisolate.dev/airlock=workforce-cost,aisolate.dev/role=airlock}:8082"))
                .toList());
    assertThat(policy.getSpec().getIngress().getLast())
        .isEqualTo(
            new NetworkPolicyIngressRuleBuilder()
                .withFrom(
                    new NetworkPolicyPeerBuilder()
                        .withPodSelector(
                            new LabelSelectorBuilder()
                                .withMatchLabels(
                                    Map.of(Renderer.AIRLOCK, BORROWER, Renderer.ROLE, "airlock"))
                                .build())
                        .build())
                .withPorts(lendingPort())
                .build());
    assertThat(policy.getSpec().getEgress()).isEqualTo(before.getSpec().getEgress());
    // The lending pod compares a header's hash, so it never holds the secret itself
    Secret lending = findSecret(objects, "hr-hr-contracts-v2-lending");
    assertThat(SECRET_SHA256).matches("[0-9a-f]{64}");
    assertThat(readFile(lending, "lent.json"))
        .isEqualTo(
            "{\"to\":[{\"space\":\"planning\",\"airlock\":\"workforce-cost\","
                + "\"tools\":[\"read_headcount\"],\"secretSha256\":\""
                + SECRET_SHA256
                + "\"}]}");
    assertThat(readFile(lending, "borrowed.json")).isEqualTo("{\"from\":[]}");
    assertThat(lending.getData().keySet())
        .allSatisfy(file -> assertThat(readFile(lending, file)).doesNotContain(SECRET));
  }

  @Test
  void givenALending_whenItsLentFileIsRendered_thenTheReaderHoldsTheSameEntries() {
    // Arrange: hr-contracts' v2 lends workforce-cost two tools in an order that is not their names'
    LendingView view = lends("read_vacancies", "read_headcount");

    // Act: the file under the name the lending version's pods read it by, read as they read it
    Secret lending =
        findSecret(
            renderer.render(LENDER_RELEASE, LENDER_V2, OWNERS, view), "hr-hr-contracts-v2-lending");
    Lent lent = Lent.parse(readFile(lending, Lent.FILE));

    // Assert: the controller writes from LendingView.Lent and the pods read Lent; this is what
    // keeps the two in step
    Lent.Entry borrower =
        new Lent.Entry(
            PLANNING, BORROWER, List.of("read_vacancies", "read_headcount"), SECRET_SHA256);
    assertThat(lent.to()).containsExactly(borrower);
    assertThat(lent.holderOf(SECRET)).contains(borrower);
  }

  @Test
  void givenABorrowing_whenItsBorrowedFileIsRendered_thenTheReaderHoldsTheSameEntries() {
    // Arrange: workforce-cost borrows two tools of hr-contracts' v2, in an order that is not their
    // names', and v2 is a connector, so that the kind read back is the view's and no default
    LendingView view =
        new LendingView(
            List.of(),
            List.of(
                new LendingView.Borrowed(
                    HR,
                    LENDER,
                    "v2",
                    Borrowed.CONNECTOR,
                    SECRET,
                    List.of("read_vacancies", "read_headcount"))));

    // Act: the file under the name the borrowing version's airlock pod reads it by, read as it
    // reads it
    Secret lending =
        findSecret(
            renderer.render(BORROWER_RELEASE, BORROWER_V1, OWNERS, view),
            "planning-workforce-cost-v1-lending");
    Borrowed borrowed = Borrowed.parse(readFile(lending, Borrowed.FILE));

    // Assert: the controller writes from LendingView.Borrowed and the pod reads Borrowed, which
    // takes no url but the lending version's Service on its lending port; this is what keeps the
    // two in step
    Borrowed.Entry lender =
        new Borrowed.Entry(
            HR,
            LENDER,
            "v2",
            Borrowed.CONNECTOR,
            "http://"
                + Renderer.airlockPodName(HR, LENDER, "v2")
                + ":"
                + Renderer.LENDING_PORT
                + "/lending/mcp",
            SECRET,
            List.of("read_vacancies", "read_headcount"));
    assertThat(borrowed.lendings()).containsExactly(lender);
  }

  @Test
  void
      givenAVersionWhoseAirlockBorrows_whenRendered_thenItsFileHoldsTheSecretAndTheAddressAndItsPolicyReachesThatVersionsAirlockPodOn8082Alone() {
    // Arrange: workforce-cost borrows read_headcount, which hr-contracts' v2 lends
    LendingView view = borrows("v2", "read_headcount");

    // Act
    List<HasMetadata> objects = renderer.render(BORROWER_RELEASE, BORROWER_V1, OWNERS, view);
    List<HasMetadata> none = renderer.render(BORROWER_RELEASE, BORROWER_V1, OWNERS);

    // Assert: the lending version's airlock pod alone, on the lending port alone, right after the
    // rule to its own MCP server; a pod selector alone, which reaches no other namespace
    NetworkPolicy policy = findPolicy(objects, BORROWER_POD);
    NetworkPolicy before = findPolicy(none, BORROWER_POD);
    String mcpServer =
        "aisolate.dev/airlock=workforce-cost,aisolate.dev/role=tool-server,"
            + "aisolate.dev/version=v1:8081";
    List<String> expected = new ArrayList<>(egressPeers(before));
    assertThat(expected).contains(mcpServer);
    expected.add(
        expected.indexOf(mcpServer) + 1,
        "aisolate.dev/airlock=hr-contracts,aisolate.dev/role=airlock,aisolate.dev/version=v2:8082");
    assertThat(egressPeers(policy)).containsExactlyElementsOf(expected);
    assertThat(policy.getSpec().getEgress())
        .contains(
            new NetworkPolicyEgressRuleBuilder()
                .withTo(
                    new NetworkPolicyPeerBuilder()
                        .withPodSelector(
                            new LabelSelectorBuilder()
                                .withMatchLabels(
                                    Map.of(
                                        Renderer.AIRLOCK,
                                        LENDER,
                                        Renderer.ROLE,
                                        "airlock",
                                        Renderer.VERSION,
                                        "v2"))
                                .build())
                        .build())
                .withPorts(lendingPort())
                .build());
    assertThat(policy.getSpec().getIngress()).isEqualTo(before.getSpec().getIngress());
    Secret lending = findSecret(objects, "planning-workforce-cost-v1-lending");
    assertThat(readFile(lending, "borrowed.json"))
        .isEqualTo(
            "{\"from\":[{\"space\":\"hr\",\"airlock\":\"hr-contracts\",\"version\":\"v2\","
                + "\"kind\":\"airlock\","
                + "\"url\":\"http://hr-hr-contracts-v2-airlock:8082/lending/mcp\",\"secret\":\""
                + SECRET
                + "\",\"tools\":[\"read_headcount\"]}]}");
    assertThat(readFile(lending, "lent.json")).isEqualTo("{\"to\":[]}");
    // The MCP server neither holds what is borrowed nor reaches the lending pod
    assertThat(findDeployment(objects, BORROWER_MCP)).isEqualTo(findDeployment(none, BORROWER_MCP));
    assertThat(findPolicy(objects, BORROWER_MCP)).isEqualTo(findPolicy(none, BORROWER_MCP));
    assertThat(findService(objects, BORROWER_MCP)).isEqualTo(findService(none, BORROWER_MCP));
  }

  static Stream<Arguments> lendingsMadeChangedAndWithdrawn() {
    LendingView nothing = new LendingView(List.of(), List.of());
    return Stream.of(
        arguments(
            named("the lending version", LENDER_V2),
            LENDER_RELEASE,
            "hr-hr-contracts-v2",
            List.of(
                LendingView.NONE,
                lends("read_headcount"),
                lends("read_headcount", "read_vacancies"),
                // lending.version moved to v1: v2 lends nothing
                nothing,
                LendingView.NONE)),
        arguments(
            named("the version the lending moves to", LENDER_V1),
            LENDER_RELEASE,
            "hr-hr-contracts-v1",
            List.of(
                LendingView.NONE,
                nothing,
                nothing,
                lends("read_headcount", "read_vacancies"),
                LendingView.NONE)),
        arguments(
            named("a version of the borrowing airlock", BORROWER_V1),
            BORROWER_RELEASE,
            "planning-workforce-cost-v1",
            List.of(
                LendingView.NONE,
                borrows("v2", "read_headcount"),
                borrows("v2", "read_headcount", "read_vacancies"),
                borrows("v1", "read_headcount", "read_vacancies"),
                LendingView.NONE)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("lendingsMadeChangedAndWithdrawn")
  void
      givenALendingMadeChangedOrWithdrawn_whenRendered_thenNoDeploymentConfigMapOrRevisionOfEitherAirlockChanges(
          String version, Configuration release, String prefix, List<LendingView> views) {
    // Arrange: the Deployments are Recreate, so a template that changed would stop every pod of
    // the version before its replacements start: one team's decision would interrupt another's

    // Act
    List<List<HasMetadata>> renders =
        views.stream().map(view -> renderer.render(release, version, OWNERS, view)).toList();

    // Assert: whole objects, so a checksum of the Secret or a revision anywhere would show
    List<HasMetadata> first = renders.getFirst();
    TreeSet<String> changed = new TreeSet<>();
    for (List<HasMetadata> render : renders) {
      assertThat(render).extracting(RendererTest::kindName).isEqualTo(listKindNames(first));
      assertThat(of(render, Deployment.class)).isEqualTo(of(first, Deployment.class));
      assertThat(of(render, ConfigMap.class)).isEqualTo(of(first, ConfigMap.class));
      for (int i = 0; i < first.size(); i++) {
        if (!render.get(i).equals(first.get(i))) {
          changed.add(kindName(first.get(i)));
        }
      }
    }
    assertThat(changed)
        .containsExactly("NetworkPolicy/" + prefix + "-airlock", "Secret/" + prefix + "-lending");
    assertThat(renders.getLast()).isEqualTo(first);
  }

  @ParameterizedTest
  @ValueSource(strings = {LENDER_V1, LENDER_V2})
  void
      givenAnAirlockWithALendingBlock_whenItsVersionsAreRendered_thenTheirAirlockDocumentAndRevisionAreThoseWithoutIt(
          String version) {
    // Arrange: the same hr-contracts without its block; the release itself is another
    Configuration without = lenderRelease(null);
    assertThat(LENDER_RELEASE.airlocks().get(LENDER).spec().lending()).isNotNull();
    assertThat(LENDER_RELEASE.revision()).isNotEqualTo(without.revision());

    // Act
    List<HasMetadata> objects = renderer.render(LENDER_RELEASE, version, OWNERS);
    List<HasMetadata> before = renderer.render(without, version, OWNERS);

    // Assert: a version's revision hashes its Airlock's document, so a block served would restart
    // its pods; the controller reads the block from the resource, never from the pods' files
    assertThat(of(objects, ConfigMap.class).getFirst().getData().get("Airlock-hr-contracts.yaml"))
        .doesNotContain("lending");
    assertThat(Renderer.selectServedDocuments(LENDER_RELEASE, version).revision())
        .isEqualTo(Renderer.selectServedDocuments(without, version).revision());
    assertThat(objects).isEqualTo(before);
  }

  @Test
  void givenAVersionThatOnlyBorrows_whenRendered_thenNoMcpServerAndNoToolServerUrl() {
    // Arrange: workforce-cost's v1 has code and lists hr-contracts' read_headcount alone
    Configuration release = borrowerRelease(List.of("hr-contracts/read_headcount"));

    // Act
    List<HasMetadata> objects =
        renderer.render(release, BORROWER_V1, OWNERS, borrows("v2", "read_headcount"));

    // Assert: a borrowed name is no tool of the pod that lists it, so an MCP server would serve
    // nothing; the airlock pod calls the lending pod itself
    assertThat(names(objects, "Deployment")).containsExactly(BORROWER_POD);
    assertThat(names(objects, "NetworkPolicy")).containsExactly(BORROWER_POD);
    assertThat(names(objects, "Service")).containsExactly(BORROWER_POD);
    Deployment airlock = findDeployment(objects, BORROWER_POD);
    assertThat(listEnvNames(airlock))
        .contains("AISOLATE_CODE_DIGEST", "AISOLATE_LENDING_DIR")
        .doesNotContain("AISOLATE_TOOL_SERVER_URL");
    assertThat(egressPeers(findPolicy(objects, BORROWER_POD)))
        .noneMatch(peer -> peer.endsWith(":8081"))
        .contains(
            "aisolate.dev/airlock=hr-contracts,aisolate.dev/role=airlock,"
                + "aisolate.dev/version=v2:8082");
  }

  @Test
  void givenTwoLendings_whenRendered_thenTheFilesAndTheRulesAreSortedByAirlock() {
    // Arrange: hr-contracts' v2 lends to two airlocks and its airlock borrows from two, each pair
    // given out of order; tools in an order of their own; payroll lent by a connector, so that
    // each entry's kind is seen to follow it
    String otherSecret = "Zx8Wv7Ut6Sr5Qp4On3Ml2Kj1Ih0Gf9Ed8Cb7Ba6_-Yx";
    String otherSha256 = LendingSecrets.sha256Hex(otherSecret);
    LendingView view =
        new LendingView(
            List.of(
                new LendingView.Lent(PLANNING, BORROWER, List.of("read_headcount"), SECRET_SHA256),
                new LendingView.Lent(
                    "finance", "budget", List.of("read_vacancies", "read_headcount"), otherSha256)),
            List.of(
                new LendingView.Borrowed(
                    "finance",
                    "payroll",
                    "v3",
                    Borrowed.CONNECTOR,
                    SECRET,
                    List.of("read_payroll")),
                new LendingView.Borrowed(
                    HR,
                    "hr-contracts-eu",
                    "v1",
                    Borrowed.AIRLOCK,
                    otherSecret,
                    List.of("read_contracts"))));

    // Act
    List<HasMetadata> objects = renderer.render(LENDER_RELEASE, LENDER_V2, OWNERS, view);

    // Assert: the same files and rules whatever order the view came in
    Secret lending = findSecret(objects, "hr-hr-contracts-v2-lending");
    assertThat(readFile(lending, "lent.json"))
        .isEqualTo(
            "{\"to\":["
                + "{\"space\":\"finance\",\"airlock\":\"budget\","
                + "\"tools\":[\"read_vacancies\",\"read_headcount\"],\"secretSha256\":\""
                + otherSha256
                + "\"},"
                + "{\"space\":\"planning\",\"airlock\":\"workforce-cost\","
                + "\"tools\":[\"read_headcount\"],\"secretSha256\":\""
                + SECRET_SHA256
                + "\"}]}");
    assertThat(readFile(lending, "borrowed.json"))
        .isEqualTo(
            "{\"from\":["
                + "{\"space\":\"hr\",\"airlock\":\"hr-contracts-eu\",\"version\":\"v1\","
                + "\"kind\":\"airlock\","
                + "\"url\":\"http://hr-hr-contracts-eu-v1-airlock:8082/lending/mcp\",\"secret\":\""
                + otherSecret
                + "\",\"tools\":[\"read_contracts\"]},"
                + "{\"space\":\"finance\",\"airlock\":\"payroll\",\"version\":\"v3\","
                + "\"kind\":\"connector\","
                + "\"url\":\"http://finance-payroll-v3-airlock:8082/lending/mcp\",\"secret\":\""
                + SECRET
                + "\",\"tools\":[\"read_payroll\"]}]}");
    NetworkPolicy policy = findPolicy(objects, LENDER_POD);
    assertThat(ingressPeers(policy))
        .filteredOn(peer -> peer.endsWith(":8082"))
        .containsExactly(
            "{aisolate.dev/airlock=budget,aisolate.dev/role=airlock}:8082",
            "{aisolate.dev/airlock=workforce-cost,aisolate.dev/role=airlock}:8082");
    assertThat(egressPeers(policy))
        .filteredOn(peer -> peer.endsWith(":8082"))
        .containsExactly(
            "aisolate.dev/airlock=hr-contracts-eu,aisolate.dev/role=airlock,"
                + "aisolate.dev/version=v1:8082",
            "aisolate.dev/airlock=payroll,aisolate.dev/role=airlock,aisolate.dev/version=v3:8082");
  }

  @Test
  void
      givenALendingWhoseEntryHasNoTools_whenRendered_thenBothFilesHoldAnEmptyToolsListInItsPlace() {
    // Arrange: an entry of each file with no tool, as a version that lists none of the tools its
    // airlock is lent still holds that lending's secret
    LendingView view =
        new LendingView(
            List.of(new LendingView.Lent(PLANNING, BORROWER, List.of(), SECRET_SHA256)),
            List.of(
                new LendingView.Borrowed(
                    "finance", "budget", "v1", Borrowed.AIRLOCK, SECRET, List.of())));

    // Act
    List<HasMetadata> objects = renderer.render(LENDER_RELEASE, LENDER_V2, OWNERS, view);

    // Assert: the key is there with an empty list, where a pod reads it, never left out
    Secret lending = findSecret(objects, "hr-hr-contracts-v2-lending");
    assertThat(readFile(lending, "lent.json"))
        .isEqualTo(
            "{\"to\":[{\"space\":\"planning\",\"airlock\":\"workforce-cost\",\"tools\":[],"
                + "\"secretSha256\":\""
                + SECRET_SHA256
                + "\"}]}");
    assertThat(readFile(lending, "borrowed.json"))
        .isEqualTo(
            "{\"from\":[{\"space\":\"finance\",\"airlock\":\"budget\",\"version\":\"v1\","
                + "\"kind\":\"airlock\","
                + "\"url\":\"http://finance-budget-v1-airlock:8082/lending/mcp\",\"secret\":\""
                + SECRET
                + "\",\"tools\":[]}]}");
  }

  @Test
  void
      givenAConnector_whenRendered_thenItsObjectsAreTheConfigMapTheAuditAndLendingSecretsItsPolicyItsDeploymentAndItsService() {
    // Arrange / Act: hr-assistant-minutes, a connector of hr-assistant's tool server minutes
    List<HasMetadata> objects = renderer.render(RELEASE, MINUTES, OWNERS);

    // Assert: the Java airlock's pod alone, as a gateway's, and what it lends with; no Ingress, as
    // no person asks it, no MCP server and no code
    assertThat(listKindNames(objects))
        .containsExactly(
            "ConfigMap/hr-acme-hr-assistant-minutes-config",
            "Secret/hr-acme-hr-assistant-minutes-audit",
            "Secret/" + MINUTES_LENDING,
            "NetworkPolicy/" + MINUTES_POD,
            "Deployment/" + MINUTES_POD,
            "Service/" + MINUTES_POD);
    assertThat(servedToolServers(objects)).containsExactly(MINUTES_SERVER);
    Deployment pod = findDeployment(objects, MINUTES_POD);
    assertThat(pod.getSpec().getTemplate().getMetadata().getLabels())
        .containsEntry(Renderer.ROLE, "airlock")
        .containsEntry(Renderer.AIRLOCK, "hr-assistant")
        .containsEntry(Renderer.VERSION, "minutes");
    assertThat(container(pod).getImage()).isEqualTo(TestSettings.SETTINGS.images().airlock());
    assertThat(container(pod).getVolumeMounts())
        .extracting(VolumeMount::getName)
        .containsExactly("config", "tmp", "audit-token", "audit-buffer", "lending");
    assertThat(pod.getSpec().getTemplate().getSpec().getVolumes())
        .extracting(Volume::getName)
        .containsExactly("config", "tmp", "audit-token", "audit-buffer", "lending");
    assertThat(findVolume(pod, "audit-buffer").getEmptyDir().getSizeLimit())
        .hasToString(Renderer.AUDIT_BUFFER_SIZE_LIMIT);
    // 8080 still declared, where the process listens: nothing reaches it
    assertThat(container(pod).getPorts())
        .extracting(ContainerPort::getName, ContainerPort::getContainerPort)
        .containsExactly(tuple("http", 8080), tuple("lending", 8082), tuple("management", 9464));
  }

  @Test
  void givenAConnector_whenRendered_thenItsServiceNamesTheLendingPortAlone() {
    // Arrange / Act
    List<HasMetadata> objects = renderer.render(RELEASE, MINUTES, OWNERS);

    // Assert: the borrowing airlocks' pods call it there by the Service's name; no Service port
    // and no Ingress reach 8080
    Service service = findService(objects, MINUTES_POD);
    assertThat(service.getSpec().getPorts())
        .extracting(ServicePort::getName, ServicePort::getPort, p -> p.getTargetPort().getIntVal())
        .containsExactly(tuple("lending", 8082, 8082));
    assertThat(service.getSpec().getSelector())
        .isEqualTo(
            Map.of(
                Renderer.ROLE,
                "airlock",
                Renderer.AIRLOCK,
                "hr-assistant",
                Renderer.VERSION,
                "minutes"));
    assertThat(of(objects, Ingress.class)).isEmpty();
  }

  @Test
  void
      givenAConnectorThatLendsToTwoAirlocks_whenRendered_thenItsPolicyAdmitsTheirPodsOn8082AndTheScraperAndNothingElse() {
    // Arrange: hr-assistant lends search_minutes from its connector to two airlocks, given out of
    // order
    String otherSha256 = LendingSecrets.sha256Hex("Zx8Wv7Ut6Sr5Qp4On3Ml2Kj1Ih0Gf9Ed8Cb7Ba6_-Yx");
    LendingView view =
        new LendingView(
            List.of(
                new LendingView.Lent(PLANNING, BORROWER, List.of("search_minutes"), SECRET_SHA256),
                new LendingView.Lent("finance", "budget", List.of("search_minutes"), otherSha256)),
            List.of());

    // Act
    List<HasMetadata> objects = renderer.render(RELEASE, MINUTES, OWNERS, view);

    // Assert: the scraper on the management port, then each borrowing airlock's pods on the
    // lending port; the ingress controller reaches no port of it
    assertThat(ingressPeers(findPolicy(objects, MINUTES_POD)))
        .containsExactly(
            "{}/{aisolate.dev/scraper=true}:" + Renderer.MANAGEMENT_PORT,
            "{aisolate.dev/airlock=budget,aisolate.dev/role=airlock}:8082",
            "{aisolate.dev/airlock=workforce-cost,aisolate.dev/role=airlock}:8082");
    // What it lends is written as for any lending version
    assertThat(Lent.parse(readFile(findSecret(objects, MINUTES_LENDING), Lent.FILE)).to())
        .extracting(Lent.Entry::airlock, Lent.Entry::secretSha256)
        .containsExactly(tuple("budget", otherSha256), tuple(BORROWER, SECRET_SHA256));
  }

  @Test
  void
      givenAConnectorWhoseGlobalSpaceAndAirlockDefineMappedModelsAndDataSources_whenRendered_thenItsEgressIsDnsTheToolServerTheCollectorTheIngestAndTheIdentityProviderAlone() {
    // Arrange: the proxy off and every host mapped: the global and the space's models on the
    // model server, the global and hr-assistant's nomic on the model host, every level's data
    // source on the database, and minutes on a host of its own
    Renderer direct =
        new Renderer(
            TestSettings.withEgressHost(
                TestSettings.withProxy(MAPPED, false),
                TestSettings.PROXIED_HOST,
                Map.of("cidr", "10.20.30.50/32", "port", 443)));
    Configuration release =
        withToolServers(RELEASE, minutesAt("https://" + MAPPED_TOOL_HOST + "/mcp"));

    // Act
    List<HasMetadata> objects = direct.render(release, MINUTES, OWNERS);
    List<HasMetadata> sibling = direct.render(release, HR_V1, OWNERS);

    // Assert: the peers whole and in order; the chat version beside it reaches the model hosts
    // and the database, and never the tool server's host
    assertThat(egressPeers(findPolicy(objects, MINUTES_POD)))
        .containsExactly(
            "k8s-app=kube-dns:53",
            MAPPED_TOOL_PEER,
            "app=tempo:4318",
            "app=backend:" + Renderer.AUDIT_INGEST_PORT,
            "app=keycloak:8080");
    assertThat(egressPeers(findPolicy(sibling, HR_POD)))
        .contains("10.20.30.50/32:443", "192.168.49.1/32:11434", "app=acme-db:5432")
        .doesNotContain(MAPPED_TOOL_PEER);
  }

  @Test
  void givenAConnectorOnAProxiedHost_whenRendered_thenNoPeerForTheHostAndTheProxysRule() {
    // Arrange / Act: minutes on the host the egress proxy lets through
    List<HasMetadata> objects = renderer.render(RELEASE, MINUTES, OWNERS);

    // Assert: the proxy's rule stands for the host, and the JVM sends it there, the host being no
    // direct one
    assertThat(egressPeers(findPolicy(objects, MINUTES_POD)))
        .containsExactly(
            "k8s-app=kube-dns:53",
            "app=tempo:4318",
            "app=backend:" + Renderer.AUDIT_INGEST_PORT,
            "app=keycloak:8080",
            "aisolate.dev/role=egress-proxy:3128");
    assertThat(findEnv(findDeployment(objects, MINUTES_POD), "JDK_JAVA_OPTIONS"))
        .startsWith("-Dhttps.proxyHost=egress -Dhttps.proxyPort=3128 ")
        .doesNotContain(TestSettings.PROXIED_HOST);
  }

  static Stream<Arguments> connectorsBesideTheProxy() {
    String mapped = "https://" + MAPPED_TOOL_HOST + "/mcp";
    String proxy = "aisolate.dev/role=egress-proxy:3128";
    List<String> common =
        List.of("app=tempo:4318", "app=backend:" + Renderer.AUDIT_INGEST_PORT, "app=keycloak:8080");
    return Stream.of(
        arguments(
            named("a mapped tool server, the identity provider reached directly", MAPPED),
            mapped,
            Stream.of(List.of("k8s-app=kube-dns:53", MAPPED_TOOL_PEER), common)
                .flatMap(List::stream)
                .toList()),
        arguments(
            named("a proxied tool server", MAPPED),
            MINUTES_URL,
            Stream.of(List.of("k8s-app=kube-dns:53"), common, List.of(proxy))
                .flatMap(List::stream)
                .toList()),
        arguments(
            named(
                "a mapped tool server, the identity provider proxied",
                TestSettings.withProxyDomains(
                    MAPPED,
                    List.of(
                        TestSettings.PROXIED_HOST,
                        TestSettings.BEDROCK_HOST,
                        "keycloak.localtest.me"))),
            mapped,
            Stream.of(List.of("k8s-app=kube-dns:53", MAPPED_TOOL_PEER), common, List.of(proxy))
                .flatMap(List::stream)
                .toList()),
        // The pod fetches its keys at the JWK set's host, which need not be the issuer's: that
        // host alone proxied still sends the pod through the proxy
        arguments(
            named(
                "a mapped tool server, the JWK set's host alone proxied, the issuer reached"
                    + " directly",
                TestSettings.withProxyDomains(
                    MAPPED,
                    List.of(
                        TestSettings.PROXIED_HOST,
                        TestSettings.BEDROCK_HOST,
                        "keycloak.aisolate-dev.svc"))),
            mapped,
            Stream.of(List.of("k8s-app=kube-dns:53", MAPPED_TOOL_PEER), common, List.of(proxy))
                .flatMap(List::stream)
                .toList()),
        // A proxied host has no peer of its own, so the collector's goes with it
        arguments(
            named(
                "a mapped tool server, the identity provider reached directly, the collector"
                    + " proxied",
                TestSettings.withProxyDomains(
                    MAPPED,
                    List.of(
                        TestSettings.PROXIED_HOST,
                        TestSettings.BEDROCK_HOST,
                        "tempo.aisolate-monitoring.svc"))),
            mapped,
            List.of(
                "k8s-app=kube-dns:53",
                MAPPED_TOOL_PEER,
                "app=backend:" + Renderer.AUDIT_INGEST_PORT,
                "app=keycloak:8080",
                proxy)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("connectorsBesideTheProxy")
  void
      givenTheProxyOn_whenAConnectorIsRendered_thenItsPolicyNamesTheProxyOnlyWhenItsToolServerTheIdentityProviderOrTheCollectorIsProxied(
          ControllerProperties settings, String url, List<String> peers) {
    // Arrange: the proxy lets every pod it admits through to every domain on its one list, the
    // proxied model hosts among them
    Renderer proxied = new Renderer(settings);
    Configuration release = withToolServers(RELEASE, minutesAt(url));

    // Act
    List<HasMetadata> connector = proxied.render(release, MINUTES, OWNERS);
    List<HasMetadata> chat = proxied.render(release, HR_V1, OWNERS);

    // Assert: the connector's peers whole, so its pod reaches the proxy only for a host it needs
    // through it; its JVM keeps its route; both policies of the chat version beside it keep the
    // proxy's rule
    assertThat(egressPeers(findPolicy(connector, MINUTES_POD))).containsExactlyElementsOf(peers);
    assertThat(findEnv(findDeployment(connector, MINUTES_POD), "JDK_JAVA_OPTIONS"))
        .startsWith("-Dhttps.proxyHost=egress -Dhttps.proxyPort=3128 ");
    assertThat(of(chat, NetworkPolicy.class))
        .hasSize(2)
        .allSatisfy(policy ->
            assertThat(egressPeers(policy)).contains("aisolate.dev/role=egress-proxy:3128"));
  }

  @Test
  void
      givenAConnector_whenRendered_thenItsEnvHoldsItsToolServerAndItsSecretByReferenceAndNoModelDataSourceOrMcpServer() {
    // Arrange / Act
    Deployment pod = findDeployment(renderer.render(RELEASE, MINUTES, OWNERS), MINUTES_POD);
    Deployment chat = findDeployment(renderer.render(RELEASE, HR_V1, OWNERS), HR_POD);

    // Assert: what lends and the person's call limit, what every airlock pod is told, then its
    // tool server; no model, data source, MCP server, conversations, gateway limit or code
    List<String> common =
        List.of(
            "AISOLATE_ISSUER_URI",
            "SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWKSETURI",
            "AISOLATE_ROLES_CLAIM",
            "JDK_JAVA_OPTIONS",
            "MANAGEMENT_OTLP_TRACING_ENDPOINT",
            "AISOLATE_AUDIT_URL",
            AUDIT_TEXT,
            "AISOLATE_AUDIT_TOKEN_FILE",
            "AISOLATE_AUDIT_BUFFER_DIR",
            "AISOLATE_AUDIT_FAIL_CLOSED",
            "AISOLATE_AUDIT_STDOUT");
    List<String> expected =
        new ArrayList<>(
            List.of(
                "AISOLATE_AIRLOCK",
                "AISOLATE_VERSION",
                "AISOLATE_CONFIG_DIR",
                "AISOLATE_CONFIG_REVISION",
                "AISOLATE_LENDING_DIR",
                "AISOLATE_TOOLS_CALLS_PER_MINUTE",
                "AISOLATE_TOOLS_PODS",
                "AISOLATE_PUBLIC_URL",
                "AISOLATE_CORS_ALLOWED_ORIGINS"));
    expected.addAll(common);
    expected.addAll(CONNECTOR_ENV);
    assertThat(listEnvNames(pod)).containsExactlyElementsOf(expected);
    assertThat(common)
        .allSatisfy(name -> assertThat(findEnv(pod, name)).isEqualTo(findEnv(chat, name)));
    assertThat(findEnv(pod, "AISOLATE_CONNECTOR_TOOL_SERVER")).isEqualTo("minutes");
    assertThat(findEnv(pod, "AISOLATE_CONNECTOR_URL")).isEqualTo(MINUTES_URL);
    assertThat(findEnv(pod, "AISOLATE_CONNECTOR_AUDIENCE")).isEqualTo("minutes-api");
    assertThat(findEnv(pod, "AISOLATE_CONNECTOR_CLIENT_ID")).isEqualTo("aisolate-minutes");
    assertThat(findEnv(pod, "AISOLATE_CONNECTOR_MAX_ANSWER_BYTES")).isEqualTo("262144");
    // The client's secret by reference alone: no object holds its value, and the pod does not
    // start without the Secret
    assertThat(Renderer.CLIENT_SECRET_KEY).isEqualTo("clientSecret");
    assertThat(listEnv(pod))
        .filteredOn(e -> e.getName().equals("AISOLATE_CONNECTOR_CLIENT_SECRET"))
        .containsExactly(
            new EnvVarBuilder()
                .withName("AISOLATE_CONNECTOR_CLIENT_SECRET")
                .withNewValueFrom()
                .withNewSecretKeyRef("clientSecret", MINUTES_SECRET, false)
                .endValueFrom()
                .build());
    assertThat(listSecretKeys(pod)).containsExactly(MINUTES_SECRET + "/clientSecret");
  }

  @Test
  void givenAConnectorWithoutAClientId_whenRendered_thenNoClientIdVariable() {
    // Arrange: minutes written without clientId, for AIsolate's own client
    Configuration release =
        withToolServers(
            RELEASE,
            new AirlockDocument.ToolServer(
                "minutes", MINUTES_URL, "minutes-api", null, MINUTES_SECRET));

    // Act
    Deployment pod = findDeployment(renderer.render(release, MINUTES, OWNERS), MINUTES_POD);

    // Assert: the pod then takes its own audience, which the controller does not know
    assertThat(listEnvNames(pod))
        .filteredOn(name -> name.startsWith("AISOLATE_CONNECTOR_"))
        .containsExactlyElementsOf(
            CONNECTOR_ENV.stream().filter(name -> !name.endsWith("_CLIENT_ID")).toList());
  }

  @Test
  void givenATokenUri_whenAConnectorIsRendered_thenItsPodIsGivenIt() {
    // Arrange: the token endpoint on Keycloak's Service, since the issuer's discovery document
    // names the public one, which the pod's policy does not reach
    Renderer withTokenUri =
        new Renderer(TestSettings.withTokenUri(TestSettings.SETTINGS, TOKEN_URI));

    // Act
    Deployment pod = findDeployment(withTokenUri.render(RELEASE, MINUTES, OWNERS), MINUTES_POD);

    // Assert: as written, after the audience the pod asks it for
    assertThat(findEnv(pod, "AISOLATE_CONNECTOR_TOKEN_URI")).isEqualTo(TOKEN_URI);
    assertThat(listEnvNames(pod))
        .filteredOn(name -> name.startsWith("AISOLATE_CONNECTOR_"))
        .containsExactly(
            "AISOLATE_CONNECTOR_TOOL_SERVER",
            "AISOLATE_CONNECTOR_URL",
            "AISOLATE_CONNECTOR_AUDIENCE",
            "AISOLATE_CONNECTOR_TOKEN_URI",
            "AISOLATE_CONNECTOR_CLIENT_ID",
            "AISOLATE_CONNECTOR_CLIENT_SECRET",
            "AISOLATE_CONNECTOR_MAX_ANSWER_BYTES");
  }

  @Test
  void givenATokenUri_whenAChatVersionAndAGatewayAreRendered_thenNeitherPodIsGivenIt() {
    // Arrange: a gateway of hr-assistant beside its chat version
    Renderer withTokenUri =
        new Renderer(TestSettings.withTokenUri(TestSettings.SETTINGS, TOKEN_URI));
    Configuration release = withGateway(withCatalogue(RELEASE), List.of("qwen", "nova"));

    // Act
    List<HasMetadata> chat = withTokenUri.render(release, HR_V1, OWNERS);
    List<HasMetadata> gateway = withTokenUri.render(release, GW, OWNERS);

    // Assert: neither exchanges a person's token, so no container of theirs is told the endpoint
    // and no object of theirs names it
    assertThat(findEnvOfEveryContainer("AISOLATE_CONNECTOR_TOKEN_URI", chat, gateway))
        .isEqualTo(
            Map.of(
                HR_POD + "/airlock",
                Optional.empty(),
                HR_MCP + "/tools",
                Optional.empty(),
                GW_POD + "/airlock",
                Optional.empty()));
    assertThat(renderYaml(withTokenUri, release, HR_V1, GW)).doesNotContain(TOKEN_URI);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = " ")
  void givenNoTokenUri_whenAConnectorIsRendered_thenItsPodHasNoTokenUriVariable(String tokenUri) {
    // Arrange: none, or a blank one, as an empty platform.identity.tokenUri may be written
    Renderer without = new Renderer(TestSettings.withTokenUri(TestSettings.SETTINGS, tokenUri));

    // Act
    List<HasMetadata> objects = without.render(RELEASE, MINUTES, OWNERS);

    // Assert: the pod then reads the endpoint from the issuer's discovery document, and a blank
    // value told to it would be no address; every object is the one of an install without it
    assertThat(listEnvNames(findDeployment(objects, MINUTES_POD)))
        .filteredOn(name -> name.startsWith("AISOLATE_CONNECTOR_"))
        .containsExactlyElementsOf(CONNECTOR_ENV);
    assertThat(objects).isEqualTo(renderer.render(RELEASE, MINUTES, OWNERS));
  }

  @Test
  void
      givenATokenUriWhoseHostAloneIsProxied_whenAConnectorIsRendered_thenItsPolicyReachesTheEgressProxy() {
    // Arrange: minutes on the host the admin maps, the issuer and the JWK set reached directly,
    // and the token endpoint on a host the egress proxy lets through
    ControllerProperties proxied =
        TestSettings.withProxyDomains(
            MAPPED, List.of(TestSettings.PROXIED_HOST, TestSettings.BEDROCK_HOST, TOKEN_HOST));
    String tokenUri = "https://" + TOKEN_HOST + "/realms/acme/protocol/openid-connect/token";
    Configuration release =
        withToolServers(RELEASE, minutesAt("https://" + MAPPED_TOOL_HOST + "/mcp"));

    // Act
    List<HasMetadata> objects =
        new Renderer(TestSettings.withTokenUri(proxied, tokenUri)).render(release, MINUTES, OWNERS);
    List<HasMetadata> without = new Renderer(proxied).render(release, MINUTES, OWNERS);

    // Assert: the pod exchanges every person's token there, so its policy reaches the proxy and
    // its JVM sends the host through it; without the endpoint nothing it needs is proxied, and its
    // policy does not reach the proxy, which would let it through to every proxied model host
    String proxy = "aisolate.dev/role=egress-proxy:3128";
    assertThat(egressPeers(findPolicy(objects, MINUTES_POD)))
        .containsExactly(
            "k8s-app=kube-dns:53",
            MAPPED_TOOL_PEER,
            "app=tempo:4318",
            "app=backend:" + Renderer.AUDIT_INGEST_PORT,
            "app=keycloak:8080",
            proxy);
    assertThat(nonProxyHosts(findDeployment(objects, MINUTES_POD))).doesNotContain(TOKEN_HOST);
    assertThat(egressPeers(findPolicy(without, MINUTES_POD))).doesNotContain(proxy);
  }

  @Test
  void
      givenAnUnproxiedTokenUriHost_whenTheProxyIsRendered_thenTheHostIsAmongTheJvmsNonProxyHosts() {
    // Arrange: the proxy on, the token endpoint on a host of its own that it does not let through
    Renderer withTokenUri =
        new Renderer(
            TestSettings.withTokenUri(
                TestSettings.SETTINGS,
                "https://" + TOKEN_HOST + "/realms/acme/protocol/openid-connect/token"));

    // Act
    Deployment pod = findDeployment(withTokenUri.render(RELEASE, MINUTES, OWNERS), MINUTES_POD);

    // Assert: the JVM would send the exchange to the proxy, which refuses a host off its list; the
    // host bypasses it as the issuer's and the JWK set's do
    assertThat(nonProxyHosts(pod))
        .contains(TOKEN_HOST, "keycloak.localtest.me", "keycloak.aisolate-dev.svc");
  }

  /** The hosts a pod's JVM reaches directly rather than through the egress proxy. */
  private static List<String> nonProxyHosts(Deployment deployment) {
    String option = "-Dhttp.nonProxyHosts=";
    return Stream.of(findEnv(deployment, "JDK_JAVA_OPTIONS").split(" "))
        .filter(o -> o.startsWith(option))
        .flatMap(o -> Stream.of(o.substring(option.length()).split("\\|")))
        .toList();
  }

  @Test
  void
      givenAConnectorWithAViewThatHoldsABorrowing_whenRendered_thenItsBorrowedFileIsEmptyAndItsPolicyHasNoLendingEgress() {
    // Arrange: beside what the connector lends, a lending to hr-assistant, which its chat version
    // borrows
    LendingView lendsAlone =
        new LendingView(
            List.of(
                new LendingView.Lent(PLANNING, BORROWER, List.of("search_minutes"), SECRET_SHA256)),
            List.of());
    LendingView view =
        new LendingView(
            lendsAlone.lent(),
            List.of(
                new LendingView.Borrowed(
                    HR, LENDER, "v2", Borrowed.AIRLOCK, SECRET, List.of("read_headcount"))));

    // Act
    List<HasMetadata> objects = renderer.render(RELEASE, MINUTES, OWNERS, view);

    // Assert: a connector borrows nothing, so it holds no lending's secret and reaches no lending
    // pod; every object is the one without the borrowing
    Secret lending = findSecret(objects, MINUTES_LENDING);
    assertThat(readFile(lending, Borrowed.FILE)).isEqualTo("{\"from\":[]}");
    assertThat(lending.getData().keySet())
        .allSatisfy(file -> assertThat(readFile(lending, file)).doesNotContain(SECRET));
    assertThat(egressPeers(findPolicy(objects, MINUTES_POD)))
        .noneMatch(peer -> peer.endsWith(":" + Renderer.LENDING_PORT));
    assertThat(objects).isEqualTo(renderer.render(RELEASE, MINUTES, OWNERS, lendsAlone));
  }

  @Test
  void
      givenAnAirlockWithAChatVersionAndAConnector_whenTheChatVersionIsRendered_thenNoToolServerReachesIt() {
    // Arrange: minutes on a host the admin maps, so that a rule to it would show
    Renderer mapped = new Renderer(MAPPED);
    Configuration release =
        withToolServers(RELEASE, minutesAt("https://" + MAPPED_TOOL_HOST + "/mcp"));

    // Act
    List<HasMetadata> chat = mapped.render(release, HR_V1, OWNERS);
    List<HasMetadata> connector = mapped.render(release, MINUTES, OWNERS);

    // Assert: its Airlock served without the key, so its pods never learn the address; no object
    // of it names a connector variable or the server's Secret; no policy of it reaches the host,
    // which the connector's pod alone reaches
    assertThat(of(chat, ConfigMap.class).getFirst().getData().get("Airlock-hr-assistant.yaml"))
        .doesNotContain("toolServers");
    assertThat(servedAirlock(chat).spec().toolServers()).isNull();
    assertThat(renderYaml(mapped, release, HR_V1))
        .doesNotContain("AISOLATE_CONNECTOR_")
        .doesNotContain(MINUTES_SECRET)
        .doesNotContain(MAPPED_TOOL_HOST + "/mcp")
        .doesNotContain("minutes-api");
    assertThat(of(chat, NetworkPolicy.class))
        .hasSize(2)
        .allSatisfy(policy -> assertThat(egressPeers(policy)).doesNotContain(MAPPED_TOOL_PEER));
    assertThat(egressPeers(findPolicy(connector, MINUTES_POD))).contains(MAPPED_TOOL_PEER);
  }

  @Test
  void givenTwoConnectorsOfOneAirlock_whenRendered_thenEachIsServedAndGivenItsOwnToolServerAlone() {
    // Arrange: hr-assistant-archive, a second connector, of archive on the host the admin maps;
    // minutes behind the proxy
    AirlockDocument.ToolServer archive =
        new AirlockDocument.ToolServer(
            "archive",
            "https://" + MAPPED_TOOL_HOST + "/archive",
            "archive-api",
            null,
            ARCHIVE_SECRET);
    AirlockDocument.ToolServer moved =
        new AirlockDocument.ToolServer(
            "archive", archive.url() + "/v2", "archive-api", null, ARCHIVE_SECRET);
    Configuration release =
        withConnector(withToolServers(RELEASE, MINUTES_SERVER, archive), ARCHIVE, "archive");
    Configuration changed = withToolServers(release, MINUTES_SERVER, moved);
    Renderer mapped = new Renderer(MAPPED);

    // Act
    List<HasMetadata> minutes = mapped.render(release, MINUTES, OWNERS);
    List<HasMetadata> other = mapped.render(release, ARCHIVE, OWNERS);

    // Assert: each is served its own tool server alone, told of it alone, reads its own Secret
    // alone and reaches its own host alone
    assertThat(servedToolServers(minutes)).containsExactly(MINUTES_SERVER);
    assertThat(servedToolServers(other)).containsExactly(archive);
    Deployment minutesPod = findDeployment(minutes, MINUTES_POD);
    Deployment otherPod = findDeployment(other, ARCHIVE_POD);
    assertThat(findEnv(minutesPod, "AISOLATE_CONNECTOR_TOOL_SERVER")).isEqualTo("minutes");
    assertThat(findEnv(otherPod, "AISOLATE_CONNECTOR_TOOL_SERVER")).isEqualTo("archive");
    assertThat(findEnv(otherPod, "AISOLATE_CONNECTOR_URL")).isEqualTo(archive.url());
    assertThat(listSecretKeys(minutesPod)).containsExactly(MINUTES_SECRET + "/clientSecret");
    assertThat(listSecretKeys(otherPod)).containsExactly(ARCHIVE_SECRET + "/clientSecret");
    assertThat(egressPeers(findPolicy(minutes, MINUTES_POD))).doesNotContain(MAPPED_TOOL_PEER);
    assertThat(egressPeers(findPolicy(other, ARCHIVE_POD))).contains(MAPPED_TOOL_PEER);
    // A change to one server restarts its connector alone
    assertThat(Renderer.selectServedDocuments(changed, ARCHIVE).revision())
        .isNotEqualTo(Renderer.selectServedDocuments(release, ARCHIVE).revision());
    assertThat(List.of(MINUTES, HR_V1))
        .allSatisfy(version ->
            assertThat(Renderer.selectServedDocuments(changed, version).revision())
                .isEqualTo(Renderer.selectServedDocuments(release, version).revision()));
  }

  @Test
  void
      givenALendingFromAConnectorAndOneFromAnAirlock_whenTheirBorrowerIsRendered_thenItsFileNamesEachKindAndBorrowedReadsIt() {
    // Arrange: workforce-cost borrows read_headcount of hr-contracts' v2, a chat version, and
    // search_minutes of hr-assistant's connector
    String otherSecret = "Zx8Wv7Ut6Sr5Qp4On3Ml2Kj1Ih0Gf9Ed8Cb7Ba6_-Yx";
    LendingView view =
        new LendingView(
            List.of(),
            List.of(
                new LendingView.Borrowed(
                    HR, LENDER, "v2", Borrowed.AIRLOCK, otherSecret, List.of("read_headcount")),
                new LendingView.Borrowed(
                    "hr-acme",
                    "hr-assistant",
                    "minutes",
                    Borrowed.CONNECTOR,
                    SECRET,
                    List.of("search_minutes"))));

    // Act: the file as the borrowing version's airlock pod reads it
    String file =
        readFile(
            findSecret(
                renderer.render(BORROWER_RELEASE, BORROWER_V1, OWNERS, view),
                "planning-workforce-cost-v1-lending"),
            Borrowed.FILE);
    Borrowed borrowed = Borrowed.parse(file);

    // Assert: each entry's kind, written from the lending version's document, read back by the
    // pod's reader, which takes it from this file alone
    assertThat(file)
        .contains("\"version\":\"minutes\",\"kind\":\"connector\"")
        .contains("\"version\":\"v2\",\"kind\":\"airlock\"");
    assertThat(borrowed.lendings())
        .extracting(Borrowed.Entry::airlock, Borrowed.Entry::kind, Borrowed.Entry::connector)
        .containsExactly(
            tuple("hr-assistant", Borrowed.CONNECTOR, true),
            tuple(LENDER, Borrowed.AIRLOCK, false));
  }

  /** The Airlock a version's ConfigMap serves its pods. */
  private static AirlockDocument servedAirlock(List<HasMetadata> objects) {
    return ConfigurationLoader.parse(of(objects, ConfigMap.class).getFirst().getData())
        .airlocks()
        .get("hr-assistant");
  }

  /** The tool servers of the Airlock a version's ConfigMap serves its pods. */
  private static List<AirlockDocument.ToolServer> servedToolServers(List<HasMetadata> objects) {
    return servedAirlock(objects).toolServers();
  }

  /** minutes at {@code url}, its other fields the fixture's. */
  private static AirlockDocument.ToolServer minutesAt(String url) {
    return new AirlockDocument.ToolServer(
        "minutes",
        url,
        MINUTES_SERVER.audience(),
        MINUTES_SERVER.clientId(),
        MINUTES_SERVER.secretRef());
  }

  /** The release with hr-assistant defining {@code toolServers} in place of its own. */
  private static Configuration withToolServers(
      Configuration release, AirlockDocument.ToolServer... toolServers) {
    AirlockDocument hr = release.airlocks().get("hr-assistant");
    Map<String, AirlockDocument> airlocks = new LinkedHashMap<>(release.airlocks());
    airlocks.put(
        hr.name(),
        new AirlockDocument(
            hr.metadata(), TestResources.withToolServers(hr.spec(), List.of(toolServers))));
    return new Configuration(
        release.revision(),
        release.global(),
        release.spaces(),
        airlocks,
        release.airlockVersions());
  }

  /**
   * The release with {@code name}, a connector of hr-assistant labelled {@code toolServer}, listing
   * that tool server's {@code search_<toolServer>}.
   */
  private static Configuration withConnector(
      Configuration release, String name, String toolServer) {
    Map<String, AirlockVersionDocument> versions = new LinkedHashMap<>(release.airlockVersions());
    versions.put(
        name,
        new AirlockVersionDocument(
            new Metadata(name),
            TestResources.connector(
                "hr-assistant", toolServer, toolServer, List.of("search_" + toolServer))));
    return new Configuration(
        release.revision(), release.global(), release.spaces(), release.airlocks(), versions);
  }

  /** hr-contracts' v2 lends {@code tools} to workforce-cost. */
  private static LendingView lends(String... tools) {
    return new LendingView(
        List.of(new LendingView.Lent(PLANNING, BORROWER, List.of(tools), SECRET_SHA256)),
        List.of());
  }

  /** workforce-cost borrows {@code tools} of hr-contracts, lent by its version {@code version}. */
  private static LendingView borrows(String version, String... tools) {
    return new LendingView(
        List.of(),
        List.of(
            new LendingView.Borrowed(
                HR, LENDER, version, Borrowed.AIRLOCK, SECRET, List.of(tools))));
  }

  /** hr's release: hr-contracts with {@code lending}, or none, and its v1 and v2. */
  private static Configuration lenderRelease(AirlockDocument.Lending lending) {
    return release(
        HR,
        new AirlockDocument(
            new Metadata(LENDER), TestResources.withLending(TestResources.airlockIn(HR), lending)),
        new AirlockVersionDocument(
            new Metadata(LENDER_V1), TestResources.chatVersion(LENDER, "v1", LENDER_TOOLS)),
        new AirlockVersionDocument(
            new Metadata(LENDER_V2), TestResources.chatVersion(LENDER, "v2", LENDER_TOOLS)));
  }

  /** planning's release: workforce-cost and its v1, with code, listing {@code tools}. */
  private static Configuration borrowerRelease(List<String> tools) {
    return release(
        PLANNING,
        new AirlockDocument(new Metadata(BORROWER), TestResources.airlockIn(PLANNING)),
        new AirlockVersionDocument(
            new Metadata(BORROWER_V1), TestResources.chatVersion(BORROWER, "v1", tools)));
  }

  /** The release of {@code space}, a second team's beside the fixture's, as the loader reads it. */
  private static Configuration release(
      String space, AirlockDocument airlock, AirlockVersionDocument... versions) {
    return ConfigurationLoader.parse(
        Renderer.buildFiles(
            Stream.concat(
                Stream.of(
                    RELEASE.global(),
                    new SpaceDocument(new Metadata(space), TestResources.space(space).getSpec()),
                    airlock),
                Stream.of(versions))));
  }

  private static NetworkPolicyPort lendingPort() {
    return new NetworkPolicyPortBuilder()
        .withProtocol("TCP")
        .withPort(new IntOrString(Renderer.LENDING_PORT))
        .build();
  }

  /**
   * {@code <deployment>/<container>} of every container of every Deployment, init containers too,
   * to its {@code AISOLATE_TOOLS_*} variables as {@code name=value}, in their order.
   */
  @SafeVarargs
  private static Map<String, List<String>> findToolsEnv(List<HasMetadata>... objects) {
    Map<String, List<String>> env = new HashMap<>();
    for (List<HasMetadata> some : objects) {
      for (Deployment deployment : of(some, Deployment.class)) {
        var pod = deployment.getSpec().getTemplate().getSpec();
        Stream.concat(pod.getInitContainers().stream(), pod.getContainers().stream())
            .forEach(container ->
                env.put(
                    deployment.getMetadata().getName() + "/" + container.getName(),
                    container.getEnv().stream()
                        .filter(e -> e.getName().startsWith("AISOLATE_TOOLS_"))
                        .map(e -> e.getName() + "=" + e.getValue())
                        .toList()));
      }
    }
    return env;
  }

  /**
   * {@code <deployment>/<container>} of every container of every Deployment, init containers too,
   * to its {@code AISOLATE_CONVERSATIONS_URL}.
   */
  @SafeVarargs
  private static Map<String, Optional<String>> findConversationsUrls(List<HasMetadata>... objects) {
    return findEnvOfEveryContainer(CONVERSATIONS, objects);
  }

  /**
   * {@code <deployment>/<container>} of every container of every Deployment, init containers too,
   * to its variable {@code name}.
   */
  @SafeVarargs
  private static Map<String, Optional<String>> findEnvOfEveryContainer(
      String name, List<HasMetadata>... objects) {
    Map<String, Optional<String>> values = new HashMap<>();
    for (List<HasMetadata> some : objects) {
      for (Deployment deployment : of(some, Deployment.class)) {
        var pod = deployment.getSpec().getTemplate().getSpec();
        Stream.concat(pod.getInitContainers().stream(), pod.getContainers().stream())
            .forEach(container ->
                values.put(
                    deployment.getMetadata().getName() + "/" + container.getName(),
                    container.getEnv().stream()
                        .filter(e -> e.getName().equals(name))
                        .map(EnvVar::getValue)
                        .findFirst()));
      }
    }
    return values;
  }

  private static List<String> secretVolumes(Deployment deployment) {
    return deployment.getSpec().getTemplate().getSpec().getVolumes().stream()
        .filter(v -> v.getSecret() != null)
        .map(v -> v.getSecret().getSecretName())
        .toList();
  }

  static Stream<Arguments> changes() {
    return Stream.of(
        Arguments.of(
            "another airlock's description",
            "airlocks.yaml",
            (UnaryOperator<String>) y -> y.replace("Founders finance", "Founders"),
            false,
            false),
        Arguments.of(
            "another version's prompt",
            "airlock-versions.yaml",
            (UnaryOperator<String>) y -> y.replace("founders only", "founders, only"),
            false,
            false),
        Arguments.of(
            "the airlock's roles",
            "airlocks.yaml",
            (UnaryOperator<String>) y -> y.replace(", hr]", "]"),
            true,
            true),
        Arguments.of(
            "the version's jar digest",
            "airlock-versions.yaml",
            (UnaryOperator<String>) y -> y.replace("sha256:784c", "sha256:884c"),
            true,
            false),
        // Its pods read the list at start: without a new revision they would keep the old one
        Arguments.of(
            "the version's testers",
            "airlock-versions.yaml",
            (UnaryOperator<String>) y -> addDraft(y, "[eric@example.com]"),
            true,
            false),
        // One team's lending never restarts its own pods: they are served the Airlock without it
        Arguments.of(
            "its Airlock gains a lending",
            "airlocks.yaml",
            (UnaryOperator<String>)
                y ->
                    y.replace(
                        "callers: [\"*\"]\n  llms:",
                        "callers: [\"*\"]\n  lending:\n    version: v1\n    to:\n"
                            + "      - {space: planning, airlock: workforce-cost,"
                            + " tools: [read_records]}\n  llms:"),
            false,
            false),
        // A version is served no tool server but the one its connector block names: a server
        // added beside restarts no pod, since no connector names it yet
        Arguments.of(
            "its Airlock gains a tool server",
            "airlocks.yaml",
            (UnaryOperator<String>)
                y ->
                    y.replace(
                        "  toolServers:\n",
                        "  toolServers:\n"
                            + "    - {id: archive, url: https://archive.internal.example/mcp,"
                            + " audience: archive-api, secretRef:"
                            + " hr-acme-hr-assistant-ts-archive-k3x9pa}\n"),
            false,
            false),
        // The connector's pod reads the address at start, so it restarts; the chat version never
        // learnt the address, so it does not
        Arguments.of(
            "its tool server's address changes",
            "airlocks.yaml",
            (UnaryOperator<String>) y -> y.replace(MINUTES_URL, MINUTES_URL + "/v2"),
            false,
            true));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("changes")
  void givenOneDocumentChanged_whenRendered_thenOnlyAVersionServingItGetsANewRevision(
      String change,
      String file,
      UnaryOperator<String> edit,
      boolean restartsTheChatVersion,
      boolean restartsTheConnector)
      throws IOException {
    // Arrange: a fixture string that drifted would leave the release as it is
    Configuration changed = parse(file, edit);
    assertThat(changed.revision()).isNotEqualTo(RELEASE.revision());

    // Act
    String before = Renderer.selectServedDocuments(RELEASE, HR_V1).revision();
    String after = Renderer.selectServedDocuments(changed, HR_V1).revision();
    String connectorBefore = Renderer.selectServedDocuments(RELEASE, MINUTES).revision();
    String connectorAfter = Renderer.selectServedDocuments(changed, MINUTES).revision();

    // Assert: a pod restarts when what it serves changes, never for a sibling's change
    assertThat(after.equals(before)).isEqualTo(!restartsTheChatVersion);
    assertThat(connectorAfter.equals(connectorBefore)).isEqualTo(!restartsTheConnector);
  }

  // Survives beside the golden as a regeneration guard: discovery leaks no e-mail or secret.
  @Test
  void givenRelease_whenDiscoveryRendered_thenOnlyWhatDiscoveryListsAndNoEmailOrDocument() {
    // Arrange: owned as Releases owns it, by every Space and controlled by none
    OwnerReference space = spaceOwner("hr-acme");

    // Act
    ConfigMap discovery =
        of(renderer.renderDiscovery(List.of(RELEASE), List.of(space)), ConfigMap.class).getFirst();

    // Assert: every user's token reaches the pods that read it
    assertThat(discovery.getData()).containsOnlyKeys("hr-acme.json");
    String listed = discovery.getData().get("hr-acme.json");
    assertThat(DiscoveredAirlock.fromJson(listed))
        .extracting(DiscoveredAirlock::id)
        .containsExactly("hr-assistant", "founders-finance");
    assertThat(listed)
        .contains("\"roles\":[\"ceo\",\"hr\",\"employee\"")
        .contains("\"versions\":[{\"version\":\"v1\",\"description\":\"Pay from the tools")
        .contains("\"tools\":[\"read_records\",\"aggregate_records\"]}]")
        .doesNotContain("@example.com")
        .doesNotContain("You are the Acme HR assistant")
        .doesNotContain("jdbc:")
        .doesNotContain("secretRef")
        .doesNotContain("models.example.com");
    assertThat(discovery.getMetadata().getOwnerReferences()).containsExactly(space);
  }

  @Test
  void givenDraftVersion_whenRendered_thenItsServedDocumentCarriesTheTesters() throws IOException {
    // Arrange: hr-assistant-v1 as a draft; founders-finance-v1 stays what it was
    Configuration release = parseWithDraft("[eric@example.com, nora@example.com]");

    // Act
    Map<String, String> served =
        of(renderer.render(release, HR_V1, OWNERS), ConfigMap.class).getFirst().getData();
    Map<String, String> sibling =
        of(renderer.render(release, FF_V1, OWNERS), ConfigMap.class).getFirst().getData();

    // Assert: the document its pods mount, where their admission reads the list
    assertThat(served.get("AirlockVersion-hr-assistant-v1.yaml"))
        .contains("  draft:\n    testers:\n    - eric@example.com\n    - nora@example.com\n");
    assertThat(ConfigurationLoader.parse(served).airlockVersions().get(HR_V1).spec().draft())
        .isEqualTo(
            new AirlockVersionDocument.Draft(List.of("eric@example.com", "nora@example.com")));
    assertThat(sibling.get("AirlockVersion-founders-finance-v1.yaml")).doesNotContain("draft");
  }

  @Test
  void givenAirlockWithToolCallers_whenRendered_thenItsVersionsServedDocumentCarriesThem()
      throws IOException {
    // Arrange: hr-assistant names two tool callers; founders-finance names none
    Configuration release = parseWithToolCallers();

    // Act
    Map<String, String> served =
        of(renderer.render(release, HR_V1, OWNERS), ConfigMap.class).getFirst().getData();
    Map<String, String> sibling =
        of(renderer.render(release, FF_V1, OWNERS), ConfigMap.class).getFirst().getData();

    // Assert: the document its pods mount, where the door's admission reads the list; an airlock
    // without one is written without the key, so the golden release keeps its revisions
    assertThat(served.get("Airlock-hr-assistant.yaml"))
        .contains("    callers:\n    - '*'\n    toolCallers:\n    - agents\n    - reporting\n");
    assertThat(ConfigurationLoader.parse(served).accessOf("hr-assistant").toolCallers())
        .containsExactly("agents", "reporting");
    assertThat(sibling.get("Airlock-founders-finance.yaml")).doesNotContain("toolCallers");
  }

  @Test
  void givenDraftVersion_whenDiscoveryRendered_thenItsEntryCarriesTheTesters() throws IOException {
    // Arrange
    Configuration release = parseWithDraft("[eric@example.com, nora@example.com]");

    // Act
    String listed =
        of(
                renderer.renderDiscovery(List.of(release), List.of(spaceOwner("hr-acme"))),
                ConfigMap.class)
            .getFirst()
            .getData()
            .get("hr-acme.json");

    // Assert: on the draft's entry alone; a version that is no draft is listed as it was
    assertThat(listed)
        .containsOnlyOnce("testers")
        .contains("\"testers\":[\"eric@example.com\",\"nora@example.com\"]");
    List<DiscoveredAirlock> discovered = DiscoveredAirlock.fromJson(listed);
    assertThat(discovered.get(0).versions())
        .extracting(DiscoveredAirlock.Version::testers)
        .containsExactly(List.of("eric@example.com", "nora@example.com"));
    assertThat(discovered.get(1).versions())
        .extracting(DiscoveredAirlock.Version::testers)
        .containsOnlyNulls();
  }

  // Survives beside the golden as a regeneration guard: discovery pods hold no airlock's code.
  @Test
  void givenRelease_whenDiscoveryRendered_thenItsPodsRunNoVersionsCodeDataOrModel() {
    // Arrange
    OwnerReference space = spaceOwner("hr-acme");

    // Act
    List<HasMetadata> objects = renderer.renderDiscovery(List.of(RELEASE), List.of(space));

    // Assert: the shared Service's pods: the mount alone, so no version's code holds a token
    Deployment pods = findDeployment(objects, Renderer.DISCOVERY);
    assertThat(pods.getSpec().getSelector().getMatchLabels())
        .containsExactly(Map.entry(Renderer.ROLE, Renderer.DISCOVERY_ROLE));
    var template = pods.getSpec().getTemplate();
    assertThat(template.getMetadata().getLabels())
        .containsEntry(Renderer.ROLE, Renderer.DISCOVERY_ROLE);
    assertThat(template.getMetadata().getAnnotations()).isEmpty();
    assertThat(template.getSpec().getVolumes())
        .extracting(Volume::getName)
        .containsExactly("tmp", "discovery");
    assertThat(template.getSpec().getContainers().getFirst().getImage())
        .isEqualTo(TestSettings.SETTINGS.images().airlock());
    assertThat(findEnv(pods, "AISOLATE_CONFIG_DISCOVERY_DIR")).isEqualTo("/etc/aisolate-discovery");
    assertThat(listEnvNames(pods))
        .noneMatch(name ->
            name.equals("AISOLATE_CONFIG_DIR")
                || name.equals("AISOLATE_AIRLOCK")
                || name.equals("AISOLATE_VERSION")
                || name.startsWith("AISOLATE_PLUGIN")
                || name.startsWith("AISOLATE_DATASOURCE_")
                || name.startsWith("AISOLATE_LLM")
                || name.equals("AISOLATE_TOOL_SERVER_URL"));
    assertThat(pods.getMetadata().getOwnerReferences()).containsExactly(space);
    NetworkPolicy policy = findPolicy(objects, Renderer.DISCOVERY);
    assertThat(policy.getSpec().getPodSelector().getMatchLabels())
        .containsExactly(Map.entry(Renderer.ROLE, Renderer.DISCOVERY_ROLE));
    assertThat(egressPeers(policy))
        .containsExactlyInAnyOrder(
            "k8s-app=kube-dns:53",
            "app=tempo:4318",
            "app=keycloak:8080",
            "aisolate.dev/role=egress-proxy:3128");
  }

  @Test
  void givenDiscoveryChanged_whenRendered_thenItsPodTemplateStaysTheSame() {
    // Arrange: what it lists changes; the pods re-read the mount
    OwnerReference space = spaceOwner("hr-acme");

    // Act
    Deployment before =
        findDeployment(
            renderer.renderDiscovery(List.of(RELEASE), List.of(space)), Renderer.DISCOVERY);
    Deployment after =
        findDeployment(renderer.renderDiscovery(List.of(), List.of(space)), Renderer.DISCOVERY);

    // Assert
    assertThat(after.getSpec().getTemplate()).isEqualTo(before.getSpec().getTemplate());
  }

  private static OwnerReference spaceOwner(String name) {
    return new OwnerReferenceBuilder()
        .withApiVersion("aisolate.dev/v1")
        .withKind("Space")
        .withName(name)
        .withUid("uid-space")
        .build();
  }

  private static OwnerReference owner(String name, String uid) {
    return new OwnerReferenceBuilder()
        .withApiVersion("aisolate.dev/v1")
        .withKind("AirlockVersion")
        .withName(name)
        .withUid(uid)
        .withController(true)
        .build();
  }

  /** The fixture documents with one file edited. */
  private static Configuration parse(String file, UnaryOperator<String> edit) throws IOException {
    Map<String, String> files = new LinkedHashMap<>();
    for (Path path : Files.list(DOCUMENTS).sorted().toList()) {
      files.put(path.getFileName().toString(), Files.readString(path));
    }
    files.computeIfPresent(file, (k, v) -> edit.apply(v));
    return ConfigurationLoader.parse(files);
  }

  /** The fixture documents with hr-assistant-v1 a draft of {@code testers}, a YAML list. */
  private static Configuration parseWithDraft(String testers) throws IOException {
    return parse("airlock-versions.yaml", y -> addDraft(y, testers));
  }

  private static String addDraft(String versions, String testers) {
    return versions.replaceFirst("version: v1", "version: v1\n  draft: {testers: " + testers + "}");
  }

  /** The fixture documents with hr-assistant naming two tool callers, the first airlock alone. */
  private static Configuration parseWithToolCallers() throws IOException {
    return parse(
        "airlocks.yaml",
        y ->
            y.replaceFirst(
                "callers: \\[\"\\*\"\\]",
                "callers: [\"*\"]\n    toolCallers: [agents, reporting]"));
  }

  /**
   * Each ingress peer as {@code {label=value,...}:port}, a namespace selector's labels before a
   * slash; {@code *} for every source or every port.
   */
  private static List<String> ingressPeers(NetworkPolicy policy) {
    return policy.getSpec().getIngress().stream()
        .flatMap((NetworkPolicyIngressRule rule) -> {
          String ports =
              rule.getPorts().isEmpty()
                  ? "*"
                  : rule.getPorts().stream()
                      .map(p -> String.valueOf(p.getPort().getIntVal()))
                      .collect(Collectors.joining(","));
          return rule.getFrom().isEmpty()
              ? Stream.of("*:" + ports)
              : rule.getFrom().stream().map(peer -> describePeer(peer) + ":" + ports);
        })
        .toList();
  }

  private static String describePeer(NetworkPolicyPeer peer) {
    if (peer.getIpBlock() != null) {
      return peer.getIpBlock().getCidr();
    }
    String pods = peer.getPodSelector() == null ? "*" : describeLabels(peer.getPodSelector());
    return peer.getNamespaceSelector() == null
        ? pods
        : describeLabels(peer.getNamespaceSelector()) + "/" + pods;
  }

  private static String describeLabels(LabelSelector selector) {
    Map<String, String> labels =
        selector.getMatchLabels() == null ? Map.of() : selector.getMatchLabels();
    return new TreeMap<>(labels)
        .entrySet().stream()
            .map(e -> e.getKey() + "=" + e.getValue())
            .collect(Collectors.joining(",", "{", "}"));
  }

  /** Each egress peer as {@code cidr:port} or {@code label=value,...:port}. */
  private static List<String> egressPeers(NetworkPolicy policy) {
    return policy.getSpec().getEgress().stream()
        .flatMap((NetworkPolicyEgressRule rule) ->
            rule.getTo().stream()
                .map(peer ->
                    (peer.getIpBlock() != null
                            ? peer.getIpBlock().getCidr()
                            : peer.getPodSelector() == null
                                ? "*"
                                : peer.getPodSelector().getMatchLabels().entrySet().stream()
                                    .map(e -> e.getKey() + "=" + e.getValue())
                                    .collect(Collectors.joining(",")))
                        + ":"
                        + (rule.getPorts().isEmpty()
                            ? "*"
                            : rule.getPorts().getFirst().getPort().getIntVal())))
        .toList();
  }

  private static List<String> names(List<HasMetadata> objects, String kind) {
    return objects.stream()
        .filter(o -> o.getKind().equals(kind))
        .map(o -> o.getMetadata().getName())
        .toList();
  }

  private static <T extends HasMetadata> List<T> of(List<HasMetadata> objects, Class<T> type) {
    return objects.stream().filter(type::isInstance).map(type::cast).toList();
  }

  private static Deployment findDeployment(List<HasMetadata> objects, String name) {
    return of(objects, Deployment.class).stream()
        .filter(d -> d.getMetadata().getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static NetworkPolicy findPolicy(List<HasMetadata> objects, String name) {
    return of(objects, NetworkPolicy.class).stream()
        .filter(p -> p.getMetadata().getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static List<EnvVar> listEnv(Deployment deployment) {
    return deployment.getSpec().getTemplate().getSpec().getContainers().getFirst().getEnv();
  }

  private static String findEnv(Deployment deployment, String name) {
    return listEnv(deployment).stream()
        .filter(e -> e.getName().equals(name))
        .map(EnvVar::getValue)
        .findFirst()
        .orElse(null);
  }

  /** {@code <secret>/<key>} of a variable read from a Secret. */
  private static String findSecretKey(Deployment deployment, String name) {
    return listEnv(deployment).stream()
        .filter(e -> e.getName().equals(name))
        .map(e -> e.getValueFrom().getSecretKeyRef())
        .map(ref -> ref.getName() + "/" + ref.getKey())
        .findFirst()
        .orElse(null);
  }

  private static List<String> listEnvNames(Deployment deployment) {
    return listEnv(deployment).stream().map(EnvVar::getName).toList();
  }

  /** {@code <secret>/<key>} of every variable read from a Secret, in env order. */
  private static List<String> listSecretKeys(Deployment deployment) {
    return listEnv(deployment).stream()
        .filter(e -> e.getValueFrom() != null && e.getValueFrom().getSecretKeyRef() != null)
        .map(e -> e.getValueFrom().getSecretKeyRef())
        .map(ref -> ref.getName() + "/" + ref.getKey())
        .toList();
  }

  private static Volume findVolume(Deployment deployment, String name) {
    return deployment.getSpec().getTemplate().getSpec().getVolumes().stream()
        .filter(v -> v.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static Container container(Deployment deployment) {
    return deployment.getSpec().getTemplate().getSpec().getContainers().getFirst();
  }

  private static VolumeMount findMount(Deployment deployment, String name) {
    return container(deployment).getVolumeMounts().stream()
        .filter(m -> m.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static Secret findSecret(List<HasMetadata> objects, String name) {
    return of(objects, Secret.class).stream()
        .filter(s -> s.getMetadata().getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static Service findService(List<HasMetadata> objects, String name) {
    return of(objects, Service.class).stream()
        .filter(s -> s.getMetadata().getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  /** One file of a Secret, as the pod mounting it reads it. */
  private static String readFile(Secret secret, String file) {
    return new String(
        Base64.getDecoder().decode(secret.getData().get(file)), StandardCharsets.UTF_8);
  }

  /** Every port a policy's rules name, ingress and egress. */
  private static List<Integer> listPolicyPorts(NetworkPolicy policy) {
    return Stream.concat(
            policy.getSpec().getIngress().stream().flatMap(rule -> rule.getPorts().stream()),
            policy.getSpec().getEgress().stream().flatMap(rule -> rule.getPorts().stream()))
        .map(port -> port.getPort().getIntVal())
        .toList();
  }

  private static String kindName(HasMetadata object) {
    return object.getKind() + "/" + object.getMetadata().getName();
  }

  private static List<String> listKindNames(List<HasMetadata> objects) {
    return objects.stream().map(RendererTest::kindName).toList();
  }
}
