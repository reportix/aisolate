package com.reportix.aisolate.controller.render;

import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.AuditIngestToken;
import com.reportix.aisolate.config.Borrowed;
import com.reportix.aisolate.config.Configuration;
import com.reportix.aisolate.config.ConfigurationLoader;
import com.reportix.aisolate.config.DataSource;
import com.reportix.aisolate.config.DiscoveredAirlock;
import com.reportix.aisolate.config.Llm;
import com.reportix.aisolate.config.Names;
import com.reportix.aisolate.config.SpaceDocument;
import com.reportix.aisolate.config.Urls;
import io.fabric8.kubernetes.api.model.ConfigMapBuilder;
import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.ContainerBuilder;
import io.fabric8.kubernetes.api.model.ContainerPort;
import io.fabric8.kubernetes.api.model.ContainerPortBuilder;
import io.fabric8.kubernetes.api.model.EnvVar;
import io.fabric8.kubernetes.api.model.EnvVarBuilder;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.IntOrString;
import io.fabric8.kubernetes.api.model.LabelSelectorBuilder;
import io.fabric8.kubernetes.api.model.ObjectMeta;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.PodSpec;
import io.fabric8.kubernetes.api.model.PodSpecBuilder;
import io.fabric8.kubernetes.api.model.Quantity;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.fabric8.kubernetes.api.model.SecretVolumeSourceBuilder;
import io.fabric8.kubernetes.api.model.ServiceBuilder;
import io.fabric8.kubernetes.api.model.ServicePort;
import io.fabric8.kubernetes.api.model.ServicePortBuilder;
import io.fabric8.kubernetes.api.model.Toleration;
import io.fabric8.kubernetes.api.model.TolerationBuilder;
import io.fabric8.kubernetes.api.model.Volume;
import io.fabric8.kubernetes.api.model.VolumeBuilder;
import io.fabric8.kubernetes.api.model.VolumeMount;
import io.fabric8.kubernetes.api.model.VolumeMountBuilder;
import io.fabric8.kubernetes.api.model.apps.DeploymentBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.IngressBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyEgressRule;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyEgressRuleBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyIngressRule;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyIngressRuleBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyPeer;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyPeerBuilder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The objects of one airlock version, every one owned by its AirlockVersion: a ConfigMap with only
 * the documents that version serves, and a pod pair, each with its Deployment, Service and
 * NetworkPolicy: the airlock pod (and its Ingress rule) and the MCP server only that pod reaches,
 * all named {@code <space>-<airlock>-<version>-...}. A version's revision covers the Global, its
 * Space, its Airlock and itself, so a sibling's change restarts none of its pods, a change to its
 * space restarts every version of the space and a change to the Global every version. A chat
 * version also has its lending Secret, which both pods mount, and its airlock pod a lending port:
 * what a lending changes is that Secret and the airlock pod's NetworkPolicy alone, so it restarts
 * no pod. A gateway is its airlock pod alone, given the models it serves and no other model or data
 * source, and nothing of lending. A connector is its airlock pod alone too, which no person asks:
 * given its tool server and no model or data source, it borrows nothing and lends as any lending
 * version, so it has a lending Secret, a Service on the lending port alone and no Ingress; its pod
 * answers 404 on that port until its lending entry is built. Pure: documents and settings in,
 * objects out; the golden test pins the output.
 */
@RequiredArgsConstructor
public final class Renderer {

  public static final String MANAGED_BY = "aisolate.dev/managed-by";
  public static final String REVISION = "aisolate.dev/revision";
  public static final String ROLE = Names.ROLE_LABEL;
  public static final String SPACE = Names.SPACE_LABEL;
  public static final String AIRLOCK = "aisolate.dev/airlock";
  public static final String VERSION = "aisolate.dev/version";

  /** The fixed label of the pods that may read {@code /actuator/prometheus}, in any namespace. */
  public static final String SCRAPER = "aisolate.dev/scraper";

  /** Actuator's port in every AIsolate pod: health and metrics, on no Service. */
  public static final int MANAGEMENT_PORT = 9464;

  static final String CONFIG_DIR = "/etc/aisolate";
  static final String AUDIT_TOKEN_DIR = "/var/run/aisolate/audit";
  static final String CODE_TOKEN_DIR = "/var/run/aisolate/code";
  static final String AUDIT_BUFFER_DIR = "/var/lib/aisolate/audit";

  /**
   * The backend's ingest port: an airlock pod hands its audit lines over and keeps its
   * conversations there, both pods of a version with code fetch it there. No pod reaches the
   * backend's API.
   */
  public static final int AUDIT_INGEST_PORT = 8085;

  /** Above the sink's 64 MB bound, so an admitted exchange's line still fits. */
  static final String AUDIT_BUFFER_SIZE_LIMIT = "96Mi";

  /**
   * The lending port of every chat version's and every connector's airlock pod, on its Service and
   * never on the Ingress: the pods of the airlocks it lends to call it there, at {@code
   * /lending/mcp}.
   */
  public static final int LENDING_PORT = 8082;

  /**
   * Where a chat version's or a connector's pods read its lending Secret, told in {@code
   * AISOLATE_LENDING_DIR}.
   */
  public static final String LENDING_DIR = "/var/run/aisolate/lending";

  /** What the version lends, with the hash of each lending's secret; both pods read it. */
  public static final String LENT_FILE = "lent.json";

  /** What its airlock borrows, with each lending's secret: the airlock pod alone reads it. */
  public static final String BORROWED_FILE = "borrowed.json";

  /**
   * The key of a tool server's Secret that holds its client's secret, which a connector's pod alone
   * reads, by reference: no object the controller writes holds the value.
   */
  public static final String CLIENT_SECRET_KEY = "clientSecret";

  /**
   * Every valid space's airlocks as discovery lists them: the ConfigMap, and the Deployment and
   * NetworkPolicy of the pods that serve it.
   */
  public static final String DISCOVERY = "aisolate-discovery";

  /** The pods behind the release's {@code aisolate} Service: discovery only, no version's code. */
  public static final String DISCOVERY_ROLE = "discovery";

  static final String DISCOVERY_DIR = "/etc/aisolate-discovery";

  static final String TMP_SIZE_LIMIT = "256Mi";

  // A version's pods fetch their artifact into /tmp, and a Python pod extracts it there too.
  static final String CODE_TMP_SIZE_LIMIT = "2Gi";

  /** At most 63 characters: a Service name is one DNS label. */
  public static final int MAX_NAME = Names.MAX_NAME;

  /** Compact, every string escaped by the mapper, keys in the order they are put. */
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final ControllerProperties settings;

  /** The airlock pod of one version, named so {@code kubectl get pods} reads. */
  public static String airlockPodName(String space, String airlock, String version) {
    return space + "-" + airlock + "-" + version + "-airlock";
  }

  /** The MCP server (tool server) of one version, reached by that version's airlock pod alone. */
  public static String mcpServerName(String space, String airlock, String version) {
    return Names.mcpServerName(space, airlock, version);
  }

  /** The Secret of one version's audit ingest token, mounted by its airlock pod alone. */
  public static String auditSecretName(String space, String airlock, String version) {
    return space + "-" + airlock + "-" + version + "-audit";
  }

  /** The Secret of one version's code token, mounted by both of its pods. */
  public static String codeSecretName(String space, String airlock, String version) {
    return space + "-" + airlock + "-" + version + "-code";
  }

  /** The ConfigMap of one version's documents, mounted by its two pods. */
  public static String configMapName(String space, String airlock, String version) {
    return space + "-" + airlock + "-" + version + "-config";
  }

  /**
   * The Secret of what one chat version's or connector's pods read of lending, {@link #LENT_FILE}
   * and {@link #BORROWED_FILE}, there whether it lends and borrows or not.
   */
  public static String lendingSecretName(String space, String airlock, String version) {
    return space + "-" + airlock + "-" + version + "-lending";
  }

  /** The objects of {@code version} with nothing lent to its airlock or by it. */
  public List<HasMetadata> render(Configuration release, String version, Owners owners) {
    return render(release, version, owners, LendingView.NONE);
  }

  /**
   * The objects of {@code version}, the name of one of the release's AirlockVersions; {@code
   * lending} is what its pods read of lending, which only its lending Secret and its airlock pod's
   * NetworkPolicy depend on.
   */
  public List<HasMetadata> render(
      Configuration release, String version, Owners owners, LendingView lending) {
    Configuration served = selectServedDocuments(release, version);
    AirlockDocument airlock = served.airlockOf(version);
    Target t =
        new Target(
            served.spaceOf(airlock.name()),
            airlock,
            served.airlockVersions().get(version),
            served,
            selectLlms(served, version),
            selectDataSources(served, version),
            served.toolServerOf(version),
            owners.of("AirlockVersion", version));
    // A connector borrows nothing: whatever its airlock is lent, its pod holds no lending's secret
    // and reaches no lending pod. It lends as any lending version, though its pod answers 404 on
    // the lending port until its lending entry is built.
    LendingView view = t.connector() ? new LendingView(lending.lent(), List.of()) : lending;
    // Applied in this order: a narrower policy is in force before the pods it narrows start.
    List<HasMetadata> objects = new ArrayList<>();
    objects.add(buildConfigMap(t));
    if (settings.auditEnabled()) {
      objects.add(buildAuditSecret(t));
    }
    if (delivers(t)) {
      objects.add(buildCodeSecret(t));
    }
    if (!t.gateway()) {
      objects.add(buildLendingSecret(t, view));
    }
    objects.add(buildAirlockPolicy(t, view));
    if (t.runsMcpServer()) {
      objects.add(buildMcpServerPolicy(t));
    }
    objects.add(buildAirlockDeployment(t));
    objects.add(
        buildService(t.airlockPod(), buildAirlockServicePorts(t), buildAirlockSelector(t), t));
    // No person asks a connector: nothing outside the cluster reaches its pod.
    if (!t.connector()) {
      objects.add(buildIngress(t));
    }
    if (t.runsMcpServer()) {
      objects.add(buildMcpServerDeployment(t));
      objects.add(
          buildService(
              t.mcpServer(),
              List.of(buildServicePort("http", 8081)),
              buildMcpServerSelector(t),
              t));
    }
    return objects;
  }

  /**
   * The documents one version's pods serve, alone: the Global, its Space, its Airlock as served to
   * it ({@link AirlockDocument#servedTo}: without its lending block, and with no tool server but
   * the one a connector names), and itself, whole. The pods check their files against this
   * revision, so a lending made, changed or withdrawn moves none and restarts no pod, and a tool
   * server restarts the connector naming it alone; the controller reads the block from the
   * resource.
   */
  public static Configuration selectServedDocuments(Configuration release, String version) {
    AirlockDocument airlock = release.airlockOf(version);
    AirlockVersionDocument served = release.airlockVersions().get(version);
    return ConfigurationLoader.parse(
        buildFiles(
            Stream.of(
                release.global(),
                release.spaceOf(airlock.name()),
                airlock.servedTo(served),
                served)));
  }

  /**
   * The models one version's airlock pod is given, in id order, their index in its env: a gateway's
   * own, so no other model's entry, credentials or host reach its pod; none for a connector, which
   * runs no model; every one a chat version sees, which its code may read. The release checks these
   * and no other.
   */
  public static List<Llm> selectLlms(Configuration release, String version) {
    AirlockVersionDocument served = release.airlockVersions().get(version);
    if (served.isConnector()) {
      return List.of();
    }
    return served.isGateway() ? release.gatewayLlmsOf(version) : release.llmsOf(version);
  }

  /**
   * The data sources one version's pods are given, in id order: none for a gateway or a connector,
   * which run no handler or tool to read one, so their pods hold no login and reach no database.
   * The release checks these and no other.
   */
  public static List<DataSource> selectDataSources(Configuration release, String version) {
    return release.airlockVersions().get(version).isChat()
        ? release.dataSourcesOf(version)
        : List.of();
  }

  /**
   * Discovery of every valid space: what it lists, {@code <space>.json} each, holding no document,
   * only {@link DiscoveredAirlock}; and the pods behind the shared {@code aisolate} Service that
   * serve it. Every asker's token reaches those pods, so they run the airlock image with no
   * documents, no jar, no data source and no model, and a chat path that reaches them is 404. They
   * re-read the mount, so their template never changes with what it lists. Owned by every Space, so
   * the cluster deletes them with the last one.
   */
  public List<HasMetadata> renderDiscovery(
      List<Configuration> releases, List<OwnerReference> spaces) {
    Map<String, String> files = new TreeMap<>();
    releases.forEach(release ->
        files.put(
            release.spaces().keySet().iterator().next() + ".json",
            DiscoveredAirlock.toJson(DiscoveredAirlock.of(release))));
    HasMetadata list =
        new ConfigMapBuilder()
            .withMetadata(buildDiscoveryMeta(Map.of(), spaces))
            .withData(files)
            .build();
    return List.of(list, buildDiscoveryPolicy(spaces), buildDiscoveryDeployment(spaces));
  }

  private ObjectMeta buildDiscoveryMeta(Map<String, String> labels, List<OwnerReference> spaces) {
    ObjectMeta meta = buildMeta(DISCOVERY, labels, null, Optional.empty());
    meta.setOwnerReferences(spaces);
    return meta;
  }

  private static Map<String, String> buildDiscoverySelector() {
    return Map.of(ROLE, DISCOVERY_ROLE);
  }

  private HasMetadata buildDiscoveryDeployment(List<OwnerReference> spaces) {
    List<EnvVar> env = new ArrayList<>();
    env.add(buildEnv("AISOLATE_CONFIG_DISCOVERY_DIR", DISCOVERY_DIR));
    env.add(buildEnv("AISOLATE_PUBLIC_URL", settings.ingress().publicUrl()));
    env.add(buildEnv("AISOLATE_CORS_ALLOWED_ORIGINS", settings.corsAllowedOrigins()));
    env.addAll(buildIdentityEnv());
    env.addAll(buildProxyEnv(false));
    env.addAll(buildTracingEnv());
    Container container =
        buildContainer(
            "discovery",
            settings.images().airlock(),
            8080,
            List.of(),
            settings.resources() == null ? null : settings.resources().airlock(),
            env,
            List.of(
                buildMount("tmp", "/tmp", false), buildMount("discovery", DISCOVERY_DIR, true)));
    PodSpec pod =
        buildPod(
            List.of(container),
            List.of(buildEmptyDir("tmp"), buildDiscoveryVolume()),
            settings.airlockPods().runtimeClassName());
    HasMetadata deployment =
        buildDeployment(
            DISCOVERY,
            buildDiscoverySelector(),
            buildDiscoverySelector(),
            settings.airlockPods().replicas(),
            pod,
            null,
            Optional.empty());
    deployment.getMetadata().setOwnerReferences(spaces);
    return deployment;
  }

  /** As an airlock pod's, without the model, the data sources or an MCP server to reach. */
  private HasMetadata buildDiscoveryPolicy(List<OwnerReference> spaces) {
    List<NetworkPolicyEgressRule> egress = new ArrayList<>();
    egress.add(Peers.egress(settings.egress().dns(), "UDP", "TCP"));
    egress.addAll(buildHostEgress(Stream.of(settings.otlpEndpoint())));
    egress.addAll(buildCommonEgress(true));
    return new NetworkPolicyBuilder()
        .withMetadata(buildDiscoveryMeta(buildDiscoverySelector(), spaces))
        .withNewSpec()
        .withPodSelector(
            new LabelSelectorBuilder().withMatchLabels(buildDiscoverySelector()).build())
        .withPolicyTypes("Ingress", "Egress")
        .withIngress(buildPublicIngress())
        .withEgress(egress)
        .endSpec()
        .build();
  }

  /** What the ingress controller reaches on 8080, and a scraper on the management port. */
  private List<NetworkPolicyIngressRule> buildPublicIngress() {
    return List.of(
        new NetworkPolicyIngressRuleBuilder()
            .withFrom(Peers.peer(settings.egress().ingressFrom()))
            .withPorts(Peers.port(8080, "TCP"))
            .build(),
        buildScraperIngress());
  }

  /**
   * One version as its pods see it: its space and airlock, its documents, its LLMs and data sources
   * as its pods are given them ({@link #selectLlms}, {@link #selectDataSources}; in id order: their
   * env index), a connector's tool server (null for any other version), its owner.
   */
  private record Target(
      SpaceDocument space,
      AirlockDocument airlock,
      AirlockVersionDocument version,
      Configuration served,
      List<Llm> llms,
      List<DataSource> dataSources,
      AirlockDocument.ToolServer toolServer,
      Optional<OwnerReference> owner) {

    /** Its name within its airlock, for example {@code v1}. */
    String label() {
      return version.spec().version();
    }

    /** The code deployed to it; null before its first deploy. */
    AirlockVersionDocument.Jar jar() {
      return version.spec().jar();
    }

    /** It serves OpenAI's chat completions for its models instead of exchanges. */
    boolean gateway() {
      return version.isGateway();
    }

    /** It lends the tools of one of its airlock's tool servers, and no person asks it. */
    boolean connector() {
      return version.isConnector();
    }

    /** Python code runs on the Python images; a version without code on the Java ones. */
    boolean python() {
      return jar() != null && jar().python();
    }

    String revision() {
      return served.revision();
    }

    String airlockPod() {
      return airlockPodName(space.name(), airlock.name(), label());
    }

    String mcpServer() {
      return mcpServerName(space.name(), airlock.name(), label());
    }

    /**
     * An MCP server only for code with a tool of its own the model may call; the airlock pod loads
     * the jar either way, for its handlers. A borrowed tool is the lending airlock's, which its
     * airlock pod calls itself: a version that only borrows would run an MCP server serving
     * nothing.
     */
    boolean runsMcpServer() {
      return version.hasCode() && !version.ownTools().isEmpty();
    }
  }

  private HasMetadata buildConfigMap(Target t) {
    return new ConfigMapBuilder()
        .withMetadata(
            buildMeta(
                configMapName(t.space().name(), t.airlock().name(), t.label()),
                Map.of(AIRLOCK, t.airlock().name(), VERSION, t.label()),
                t.revision(),
                t.owner()))
        .withData(buildFiles(documentsOf(t.served())))
        .build();
  }

  /** One file per document, in their order. */
  public static Map<String, String> buildFiles(Stream<?> documents) {
    Map<String, String> files = new LinkedHashMap<>();
    documents.forEach(
        d -> files.put(ConfigurationLoader.fileName(d), ConfigurationLoader.canonical(d)));
    return files;
  }

  /** The Global, then the spaces, then the airlocks, then the versions. */
  private static Stream<?> documentsOf(Configuration configuration) {
    return Stream.of(
            List.of(configuration.global()),
            configuration.spaces().values(),
            configuration.airlocks().values(),
            configuration.airlockVersions().values())
        .flatMap(Collection::stream);
  }

  /**
   * What selects one version's airlock pod: role, airlock and version, all immutable. The role
   * keeps it apart from the MCP server of the same version, which carries the airlock and version
   * too. Every map the objects carry is sorted, so the YAML is the same every run ({@code Map.of}
   * iterates in an order salted per JVM).
   */
  private static Map<String, String> buildAirlockSelector(Target t) {
    return new TreeMap<>(
        Map.of(ROLE, Names.AIRLOCK_ROLE, AIRLOCK, t.airlock().name(), VERSION, t.label()));
  }

  private static Map<String, String> buildMcpServerSelector(Target t) {
    return new TreeMap<>(
        Map.of(ROLE, Names.TOOL_SERVER_ROLE, AIRLOCK, t.airlock().name(), VERSION, t.label()));
  }

  private HasMetadata buildMcpServerDeployment(Target t) {
    Map<String, String> labels =
        Map.of(
            ROLE,
            Names.TOOL_SERVER_ROLE,
            SPACE,
            t.space().name(),
            AIRLOCK,
            t.airlock().name(),
            VERSION,
            t.label());
    CodeWiring code = buildCodeWiring(t);
    List<EnvVar> env = new ArrayList<>();
    env.add(buildEnv("AISOLATE_CONFIG_DIR", CONFIG_DIR));
    env.add(buildEnv("AISOLATE_CONFIG_REVISION", t.revision()));
    env.addAll(code.env());
    env.add(buildEnv("AISOLATE_LENDING_DIR", LENDING_DIR));
    env.addAll(buildDataSourceEnv(t));
    env.addAll(buildIdentityEnv());
    env.addAll(buildProxyEnv(t.python()));
    env.addAll(buildTracingEnv());
    Container tools =
        buildContainer(
            "tools",
            settings.images().toolServer(t.python()),
            8081,
            List.of(),
            settings.resources() == null ? null : settings.resources().toolServer(),
            env,
            surround(
                buildMount("config", CONFIG_DIR, true),
                code.mounts(),
                buildMount("tmp", "/tmp", false),
                buildMount("lending", LENDING_DIR, true)));
    // What the version lends alone: the secrets its airlock borrows stay in its airlock pod
    PodSpec pod =
        buildPod(
            List.of(tools),
            surround(
                buildConfigVolume(t),
                code.volumes(),
                buildEmptyDir("tmp", CODE_TMP_SIZE_LIMIT),
                buildLendingVolume(t, LENT_FILE)),
            settings.airlockPods().runtimeClassName());
    return buildDeployment(
        t.mcpServer(), labels, buildMcpServerSelector(t), 1, pod, t.revision(), t.owner());
  }

  private HasMetadata buildAirlockDeployment(Target t) {
    Map<String, String> labels =
        Map.of(
            ROLE,
            Names.AIRLOCK_ROLE,
            AIRLOCK,
            t.airlock().name(),
            SPACE,
            t.space().name(),
            VERSION,
            t.label());
    CodeWiring code = buildCodeWiring(t);
    List<EnvVar> env = new ArrayList<>();
    env.add(buildEnv("AISOLATE_AIRLOCK", t.airlock().name()));
    env.add(buildEnv("AISOLATE_VERSION", t.label()));
    env.add(buildEnv("AISOLATE_CONFIG_DIR", CONFIG_DIR));
    env.add(buildEnv("AISOLATE_CONFIG_REVISION", t.revision()));
    env.addAll(code.env());
    if (!t.gateway()) {
      env.add(buildEnv("AISOLATE_LENDING_DIR", LENDING_DIR));
      env.addAll(buildToolCallLimitEnv());
    }
    if (t.runsMcpServer()) {
      env.add(buildEnv("AISOLATE_TOOL_SERVER_URL", "http://" + t.mcpServer() + ":8081/mcp"));
    }
    env.add(buildEnv("AISOLATE_PUBLIC_URL", settings.ingress().publicUrl()));
    env.add(buildEnv("AISOLATE_CORS_ALLOWED_ORIGINS", settings.corsAllowedOrigins()));
    env.addAll(buildLlmEnv(t));
    env.addAll(buildDataSourceEnv(t));
    env.addAll(buildIdentityEnv());
    env.addAll(buildProxyEnv(t.python()));
    env.addAll(buildTracingEnv());
    env.addAll(buildAuditEnv());
    if (t.gateway()) {
      // A gateway keeps no conversations: its callers send their whole history each time.
      env.addAll(buildGatewayEnv());
    } else if (t.connector()) {
      // A connector keeps none either, as no person asks it: it is told its tool server instead.
      env.addAll(buildConnectorEnv(t));
    } else {
      env.addAll(buildConversationsEnv());
    }
    List<VolumeMount> mounts =
        surround(
            buildMount("config", CONFIG_DIR, true),
            code.mounts(),
            buildMount("tmp", "/tmp", false));
    List<Volume> volumes =
        surround(buildConfigVolume(t), code.volumes(), buildEmptyDir("tmp", CODE_TMP_SIZE_LIMIT));
    if (settings.auditEnabled()) {
      mounts.add(buildMount("audit-token", AUDIT_TOKEN_DIR, true));
      mounts.add(buildMount("audit-buffer", AUDIT_BUFFER_DIR, false));
      volumes.add(
          new VolumeBuilder()
              .withName("audit-token")
              .withNewSecret()
              .withSecretName(auditSecretName(t.space().name(), t.airlock().name(), t.label()))
              .endSecret()
              .build());
      volumes.add(
          buildEmptyDir(
              "audit-buffer",
              t.gateway()
                  ? String.valueOf(settings.gateway().auditBufferSizeLimit())
                  : AUDIT_BUFFER_SIZE_LIMIT));
    }
    List<ContainerPort> lendingPort = new ArrayList<>();
    if (!t.gateway()) {
      // In the template from the first render, lending or not: a lending then changes the
      // Secret's files, which the kubelet refreshes in place, and nothing here
      mounts.add(buildMount("lending", LENDING_DIR, true));
      volumes.add(buildLendingVolume(t));
      lendingPort.add(
          new ContainerPortBuilder().withContainerPort(LENDING_PORT).withName("lending").build());
    }
    Container container =
        buildContainer(
            "airlock",
            settings.images().airlock(t.python()),
            8080,
            lendingPort,
            settings.resources() == null ? null : settings.resources().airlock(),
            env,
            mounts);
    PodSpec pod = buildPod(List.of(container), volumes, settings.airlockPods().runtimeClassName());
    // The selector is immutable: it names the airlock version, which the Deployment name carries.
    return buildDeployment(
        t.airlockPod(),
        labels,
        buildAirlockSelector(t),
        settings.airlockPods().replicas(),
        pod,
        t.revision(),
        t.owner());
  }

  private HasMetadata buildIngress(Target t) {
    ObjectMeta meta = buildMeta(t.airlockPod(), buildAirlockSelector(t), t.revision(), t.owner());
    // An exchange streams for minutes: no buffering, a read timeout above the exchange budget.
    Map<String, String> annotations =
        new TreeMap<>(
            Map.of(
                "nginx.ingress.kubernetes.io/proxy-read-timeout", "600",
                "nginx.ingress.kubernetes.io/proxy-buffering", "off"));
    if (t.gateway()) {
      // The ingress controller's own limit (1m by default) would refuse a large request with its
      // 413 before the pod could write a refusal line. Up to twice the pod's limit the pod refuses
      // it, with its line; beyond that the ingress does, with no line and no model reached.
      annotations.put(
          "nginx.ingress.kubernetes.io/proxy-body-size",
          String.valueOf(2 * settings.gateway().maxRequestBytes()));
    }
    meta.setAnnotations(annotations);
    return new IngressBuilder()
        .withMetadata(meta)
        .withNewSpec()
        .withIngressClassName(settings.ingress().className())
        .addNewRule()
        .withHost(settings.ingress().host())
        .withNewHttp()
        .addNewPath()
        .withPath(
            "/v1/spaces/"
                + t.space().name()
                + "/airlocks/"
                + t.airlock().name()
                + "/versions/"
                + t.label()
                + "/")
        .withPathType("Prefix")
        .withNewBackend()
        .withNewService()
        .withName(t.airlockPod())
        .withNewPort()
        .withNumber(8080)
        .endPort()
        .endService()
        .endBackend()
        .endPath()
        .endHttp()
        .endRule()
        .endSpec()
        .build();
  }

  /**
   * What the airlock pod reaches and what reaches it: the ingress controller on 8080 and a scraper,
   * then the pods of each airlock this version lends to; DNS, its models' hosts or a connector's
   * tool server's, the trace collector's, its data sources', its MCP server, then each lending
   * version's airlock pod its airlock borrows from, the backend's ingest and the common peers. The
   * lending rules are a gateway's never: it runs no tool. The ingress controller's is a connector's
   * never: no person asks it. The proxy's is a connector's only when it needs it ({@link
   * #reachesThroughProxy}).
   */
  private HasMetadata buildAirlockPolicy(Target t, LendingView lending) {
    List<NetworkPolicyEgressRule> egress = new ArrayList<>();
    egress.add(Peers.egress(settings.egress().dns(), "UDP", "TCP"));
    egress.addAll(
        buildHostEgress(
            Stream.of(
                    t.llms().stream().map(Llm::url),
                    Stream.ofNullable(t.toolServer()).map(AirlockDocument.ToolServer::url),
                    Stream.of(settings.otlpEndpoint()),
                    t.dataSources().stream().map(DataSource::url))
                .flatMap(urls -> urls)));
    if (t.runsMcpServer()) {
      egress.add(
          new NetworkPolicyEgressRuleBuilder()
              .withTo(
                  new NetworkPolicyPeerBuilder()
                      .withPodSelector(
                          new LabelSelectorBuilder()
                              .withMatchLabels(buildMcpServerSelector(t))
                              .build())
                      .build())
              .withPorts(Peers.port(8081, "TCP"))
              .build());
    }
    List<NetworkPolicyIngressRule> ingress =
        new ArrayList<>(t.connector() ? List.of(buildScraperIngress()) : buildPublicIngress());
    if (!t.gateway()) {
      sortLent(lending).forEach(lent -> ingress.add(buildLendingIngress(lent)));
      sortBorrowed(lending).forEach(borrowed -> egress.add(buildLendingEgress(borrowed)));
    }
    if (settings.auditEnabled() || delivers(t)) {
      // The backend's ingest port alone: its API stays out of reach of a pod holding user tokens.
      egress.add(buildBackendIngestEgress());
    }
    egress.addAll(buildCommonEgress(!t.connector() || reachesThroughProxy(t)));
    return new NetworkPolicyBuilder()
        .withMetadata(buildMeta(t.airlockPod(), buildAirlockSelector(t), t.revision(), t.owner()))
        .withNewSpec()
        .withPodSelector(
            new LabelSelectorBuilder().withMatchLabels(buildAirlockSelector(t)).build())
        .withPolicyTypes("Ingress", "Egress")
        .withIngress(ingress)
        .withEgress(egress)
        .endSpec()
        .build();
  }

  /**
   * The airlock pods of a borrowing airlock, of every one of its versions, on the lending port
   * alone. A pod selector alone as the peer: it reaches no other namespace, and selects by the
   * borrowing airlock's id, unique in this one. The pods of its gateways and of its connectors
   * match too, since they carry the same role; only their own egress keeps them out: a gateway's
   * policy draws no lending rule, and {@link #render} empties a connector's borrowed list, so
   * neither policy reaches here. That emptying is what holds a connector's pod, which holds an
   * outside server's client secret, off every lending pod.
   */
  private static NetworkPolicyIngressRule buildLendingIngress(LendingView.Lent lent) {
    return new NetworkPolicyIngressRuleBuilder()
        .withFrom(
            buildPodPeer(new TreeMap<>(Map.of(AIRLOCK, lent.airlock(), ROLE, Names.AIRLOCK_ROLE))))
        .withPorts(Peers.port(LENDING_PORT, "TCP"))
        .build();
  }

  /**
   * The lending version's airlock pod alone, on the lending port alone: not its MCP server, not
   * another version of its airlock. A pod selector alone as the peer: no other namespace.
   */
  private static NetworkPolicyEgressRule buildLendingEgress(LendingView.Borrowed borrowed) {
    return new NetworkPolicyEgressRuleBuilder()
        .withTo(
            buildPodPeer(
                new TreeMap<>(
                    Map.of(
                        AIRLOCK,
                        borrowed.airlock(),
                        ROLE,
                        Names.AIRLOCK_ROLE,
                        VERSION,
                        borrowed.version()))))
        .withPorts(Peers.port(LENDING_PORT, "TCP"))
        .build();
  }

  private static NetworkPolicyPeer buildPodPeer(Map<String, String> labels) {
    return new NetworkPolicyPeerBuilder()
        .withPodSelector(new LabelSelectorBuilder().withMatchLabels(labels).build())
        .build();
  }

  /**
   * The backend's ingest port, where a version's code is fetched, audit lines handed over and
   * conversations kept.
   */
  private static NetworkPolicyEgressRule buildBackendIngestEgress() {
    return new NetworkPolicyEgressRuleBuilder()
        .withTo(
            new NetworkPolicyPeerBuilder()
                .withPodSelector(
                    new LabelSelectorBuilder().withMatchLabels(Map.of("app", "backend")).build())
                .build())
        .withPorts(Peers.port(AUDIT_INGEST_PORT, "TCP"))
        .build();
  }

  private HasMetadata buildMcpServerPolicy(Target t) {
    List<NetworkPolicyEgressRule> egress = new ArrayList<>();
    egress.add(Peers.egress(settings.egress().dns(), "UDP", "TCP"));
    egress.addAll(
        buildHostEgress(
            Stream.concat(
                t.dataSources().stream().map(DataSource::url),
                Stream.of(settings.otlpEndpoint()))));
    if (delivers(t)) {
      egress.add(buildBackendIngestEgress());
    }
    egress.addAll(buildCommonEgress(true));
    return new NetworkPolicyBuilder()
        .withMetadata(buildMeta(t.mcpServer(), buildMcpServerSelector(t), t.revision(), t.owner()))
        .withNewSpec()
        .withPodSelector(
            new LabelSelectorBuilder().withMatchLabels(buildMcpServerSelector(t)).build())
        .withPolicyTypes("Ingress", "Egress")
        .withIngress(
            new NetworkPolicyIngressRuleBuilder()
                .withFrom(
                    new NetworkPolicyPeerBuilder()
                        .withPodSelector(
                            new LabelSelectorBuilder()
                                .withMatchLabels(buildAirlockSelector(t))
                                .build())
                        .build())
                .withPorts(Peers.port(8081, "TCP"))
                .build(),
            buildScraperIngress())
        .withEgress(egress)
        .endSpec()
        .build();
  }

  /**
   * A scraper the cluster runs, in any namespace, by the fixed label: the management port alone,
   * where {@code /actuator/prometheus} answers without a token.
   */
  private static NetworkPolicyIngressRule buildScraperIngress() {
    return new NetworkPolicyIngressRuleBuilder()
        .withFrom(
            new NetworkPolicyPeerBuilder()
                .withNamespaceSelector(new LabelSelectorBuilder().build())
                .withPodSelector(
                    new LabelSelectorBuilder().withMatchLabels(Map.of(SCRAPER, "true")).build())
                .build())
        .withPorts(Peers.port(MANAGEMENT_PORT, "TCP"))
        .build();
  }

  /**
   * The admin's peer for each URL's host; a proxied host has none, the proxy rule covers it. The
   * release refuses a host that is neither.
   */
  private List<NetworkPolicyEgressRule> buildHostEgress(Stream<String> urls) {
    ControllerProperties.Egress egress = settings.egress();
    return urls.filter(Renderer::notBlank)
        .map(Urls::host)
        .filter(Objects::nonNull)
        .distinct()
        .filter(host -> !egress.proxies(host) && egress.hosts().containsKey(host))
        .map(host -> Peers.egress(egress.hosts().get(host)))
        .toList();
  }

  /** The backend hands this version's code to its pods: it has code and the install a backend. */
  private boolean delivers(Target t) {
    return t.version().hasCode() && settings.codeEnabled();
  }

  /**
   * What a pod needs to fetch the version's code at start: the digest it must have, the backend's
   * URL for it and the version's code token, read-only on {@code /var/run/aisolate/code}. No code,
   * none of it; no backend (headless), the digest alone, and the pod refuses to start.
   */
  private CodeWiring buildCodeWiring(Target t) {
    if (!t.version().hasCode()) {
      return new CodeWiring(List.of(), List.of(), List.of());
    }
    EnvVar digest = buildEnv("AISOLATE_CODE_DIGEST", t.jar().digest());
    if (!delivers(t)) {
      return new CodeWiring(List.of(digest), List.of(), List.of());
    }
    String url =
        String.join(
            "/",
            settings.code().url().strip().replaceAll("/+$", ""),
            t.space().name(),
            t.airlock().name(),
            t.label(),
            t.jar().digest());
    Volume token =
        new VolumeBuilder()
            .withName("code-token")
            .withNewSecret()
            .withSecretName(codeSecretName(t.space().name(), t.airlock().name(), t.label()))
            .endSecret()
            .build();
    return new CodeWiring(
        List.of(
            buildEnv("AISOLATE_CODE_URL", url),
            digest,
            buildEnv("AISOLATE_CODE_TOKEN_FILE", CODE_TOKEN_DIR + "/" + AuditIngestToken.KEY)),
        List.of(buildMount("code-token", CODE_TOKEN_DIR, true)),
        List.of(token));
  }

  /**
   * The LLM that answers by id, and every LLM the pod is given, indexed in id order: the airlock
   * pod reads its catalog here, never from the documents. Only a chat version has an LLM that
   * answers: a gateway's callers name one of its models, and no person asks a connector, which is
   * given none. A model's keys stay in its Secret: an {@code openai} one's API key, a {@code
   * bedrock} one's access key id and secret.
   */
  private static List<EnvVar> buildLlmEnv(Target t) {
    List<EnvVar> env = new ArrayList<>();
    if (t.version().isChat()) {
      env.add(buildEnv("AISOLATE_LLM", t.version().spec().llm()));
    }
    for (int i = 0; i < t.llms().size(); i++) {
      Llm llm = t.llms().get(i);
      String prefix = "AISOLATE_LLM_" + i + "_";
      env.add(buildEnv(prefix + "ID", llm.id()));
      env.add(buildEnv(prefix + "PROVIDER", llm.provider()));
      env.add(buildEnv(prefix + "URL", llm.url()));
      env.add(buildEnv(prefix + "MODEL", llm.model()));
      if (notBlank(llm.secretRef()) && AirlockVersionDocument.BEDROCK.equals(llm.provider())) {
        env.add(buildSecretEnv(prefix + "ACCESS_KEY_ID", llm.secretRef(), "accessKeyId"));
        env.add(buildSecretEnv(prefix + "SECRET_ACCESS_KEY", llm.secretRef(), "secretAccessKey"));
      } else if (notBlank(llm.secretRef())) {
        env.add(buildSecretEnv(prefix + "API_KEY", llm.secretRef(), "apiKey"));
      }
    }
    return env;
  }

  /**
   * The resolved data sources, both pods alike, indexed in id order: Spring binds them as {@code
   * aisolate.datasource[i]}; the credentials stay in each one's Secret.
   */
  private static List<EnvVar> buildDataSourceEnv(Target t) {
    List<EnvVar> env = new ArrayList<>();
    for (int i = 0; i < t.dataSources().size(); i++) {
      DataSource dataSource = t.dataSources().get(i);
      String prefix = "AISOLATE_DATASOURCE_" + i + "_";
      env.add(buildEnv(prefix + "ID", dataSource.id()));
      env.add(buildEnv(prefix + "URL", dataSource.url()));
      env.add(buildSecretEnv(prefix + "USERNAME", dataSource.secretRef(), "username"));
      env.add(buildSecretEnv(prefix + "PASSWORD", dataSource.secretRef(), "password"));
    }
    return env;
  }

  /** A pod's code additions; each list is empty when the version has no code. */
  private record CodeWiring(List<EnvVar> env, List<VolumeMount> mounts, List<Volume> volumes) {}

  /** The code additions between {@code config} and {@code tmp}, where both pods keep them. */
  @SafeVarargs
  private static <T> List<T> surround(T first, List<T> plugins, T... last) {
    List<T> all = new ArrayList<>(List.of(first));
    all.addAll(plugins);
    all.addAll(List.of(last));
    return all;
  }

  /**
   * The identity provider (JWKS) and, when rendered and {@code proxy}, the egress proxy: peers of
   * both pod kinds.
   */
  private List<NetworkPolicyEgressRule> buildCommonEgress(boolean proxy) {
    List<NetworkPolicyEgressRule> rules = new ArrayList<>();
    Map<String, Object> identity = settings.identity().egress();
    if (identity != null && !identity.isEmpty()) rules.add(Peers.egress(identity));
    if (proxy && settings.egress().proxy() != null && settings.egress().proxy().enabled()) {
      rules.add(
          new NetworkPolicyEgressRuleBuilder()
              .withTo(
                  new NetworkPolicyPeerBuilder()
                      .withPodSelector(
                          new LabelSelectorBuilder()
                              .withMatchLabels(Map.of(ROLE, "egress-proxy"))
                              .build())
                      .build())
              .withPorts(Peers.port(settings.egress().proxy().port(), "TCP"))
              .build());
    }
    return rules;
  }

  /**
   * Whether a connector's pod needs the egress proxy: its tool server's host is proxied, the
   * identity provider's (its issuer's, its JWK set's or its token endpoint's, as {@link
   * #buildProxyEnv} reads them), or the trace collector's when one is set, which the release
   * accepts behind the proxy. The proxy has one list of domains for every pod it admits, the
   * proxied model hosts among them, so a connector that reaches it for nothing it needs would reach
   * them all: it would reach more than its one outside host, the identity provider and the
   * collector.
   */
  private boolean reachesThroughProxy(Target t) {
    return Stream.concat(Stream.of(t.toolServer().url(), settings.otlpEndpoint()), identityUris())
        .filter(Renderer::notBlank)
        .map(Urls::host)
        .filter(Objects::nonNull)
        .anyMatch(settings.egress()::proxies);
  }

  /**
   * The identity provider's addresses the pods call: the issuer, the JWK set and the token endpoint
   * a connector's pod exchanges at. Each may be on a host of its own, and each such host is the
   * identity provider's for the proxy's decisions.
   */
  private Stream<String> identityUris() {
    ControllerProperties.Identity identity = settings.identity();
    return Stream.of(identity.issuerUri(), identity.jwkSetUri(), identity.tokenUri());
  }

  /**
   * The JVM's route to the outside when the proxy is rendered; a policy route alone is none. The
   * hosts the admin maps directly, and the identity provider unless it is proxied, bypass it: the
   * proxy lets through only its own domains, and the JVM would send them every HTTPS host. A Python
   * process ignores the JVM's options: it reads the same route from {@code HTTPS_PROXY} and {@code
   * NO_PROXY}, where a domain suffix is written {@code .svc}.
   */
  private List<EnvVar> buildProxyEnv(boolean python) {
    ControllerProperties.Egress egress = settings.egress();
    ControllerProperties.Proxy proxy = egress.proxy();
    if (proxy == null || !proxy.enabled()) return List.of();
    TreeSet<String> direct = new TreeSet<>(egress.hosts().keySet());
    identityUris()
        .filter(Renderer::notBlank)
        .map(Urls::host)
        .filter(Objects::nonNull)
        .forEach(direct::add);
    direct.removeIf(egress::proxies);
    direct.addAll(List.of("localhost", "*.svc", "*.cluster.local"));
    EnvVar jvm =
        buildEnv(
            "JDK_JAVA_OPTIONS",
            "-Dhttps.proxyHost="
                + proxy.host()
                + " -Dhttps.proxyPort="
                + proxy.port()
                + " -Dhttp.nonProxyHosts="
                + String.join("|", direct));
    if (!python) return List.of(jvm);
    return List.of(
        jvm,
        buildEnv("HTTPS_PROXY", "http://" + proxy.host() + ":" + proxy.port()),
        buildEnv(
            "NO_PROXY",
            direct.stream()
                .map(host -> host.startsWith("*.") ? host.substring(1) : host)
                .collect(Collectors.joining(","))));
  }

  /**
   * Where the pod sends its traces, an OTLP/HTTP base URL: the pod appends {@code /v1/traces}. None
   * without the setting, and then no span leaves the pod.
   */
  private List<EnvVar> buildTracingEnv() {
    String endpoint = settings.otlpEndpoint();
    return endpoint.isBlank()
        ? List.of()
        : List.of(buildEnv("MANAGEMENT_OTLP_TRACING_ENDPOINT", endpoint));
  }

  /**
   * The version's ingest token: the backend takes from this pod only lines naming this version.
   * Derived, so the render stays a function of the documents and the settings.
   */
  private HasMetadata buildAuditSecret(Target t) {
    return buildTokenSecret(
        t,
        auditSecretName(t.space().name(), t.airlock().name(), t.label()),
        AuditIngestToken.of(
            settings.audit().ingestKey(), t.space().name(), t.airlock().name(), t.label()));
  }

  /** The version's code token: it fetches this version's code, nothing else. */
  private HasMetadata buildCodeSecret(Target t) {
    return buildTokenSecret(
        t,
        codeSecretName(t.space().name(), t.airlock().name(), t.label()),
        AuditIngestToken.ofCode(
            settings.audit().ingestKey(), t.space().name(), t.airlock().name(), t.label()));
  }

  private HasMetadata buildTokenSecret(Target t, String name, String token) {
    return new SecretBuilder()
        .withMetadata(buildMeta(name, buildAirlockSelector(t), null, t.owner()))
        .withType("Opaque")
        .withData(Map.of(AuditIngestToken.KEY, encode(token)))
        .build();
  }

  /**
   * What the version's pods read of lending, both files always there: {@link #LENT_FILE}, the
   * airlocks it lends to with the hash of each lending's secret, and {@link #BORROWED_FILE}, the
   * lendings to its airlock with each one's kind, address and secret. No revision label: a lending
   * rewrites the files, and nothing else of the version changes with it.
   */
  private HasMetadata buildLendingSecret(Target t, LendingView lending) {
    ObjectNode lent = JSON.createObjectNode();
    ArrayNode to = lent.putArray("to");
    sortLent(lending)
        .forEach(entry -> {
          ObjectNode json =
              to.addObject().put("space", entry.space()).put("airlock", entry.airlock());
          ArrayNode tools = json.putArray("tools");
          entry.tools().forEach(tools::add);
          json.put("secretSha256", entry.secretSha256());
        });
    ObjectNode borrowed = JSON.createObjectNode();
    ArrayNode from = borrowed.putArray("from");
    sortBorrowed(lending)
        .forEach(entry -> {
          ObjectNode json =
              from.addObject()
                  .put("space", entry.space())
                  .put("airlock", entry.airlock())
                  .put("version", entry.version())
                  .put("kind", entry.kind())
                  .put("url", Borrowed.address(entry.space(), entry.airlock(), entry.version()))
                  .put("secret", entry.secret());
          ArrayNode tools = json.putArray("tools");
          entry.tools().forEach(tools::add);
        });
    return new SecretBuilder()
        .withMetadata(
            buildMeta(
                lendingSecretName(t.space().name(), t.airlock().name(), t.label()),
                buildAirlockSelector(t),
                null,
                t.owner()))
        .withType("Opaque")
        .withData(
            new TreeMap<>(
                Map.of(
                    LENT_FILE,
                    encode(JSON.writeValueAsString(lent)),
                    BORROWED_FILE,
                    encode(JSON.writeValueAsString(borrowed)))))
        .build();
  }

  /**
   * The version's lending Secret, mounted as a volume and never with {@code subPath}, which the
   * kubelet does not refresh. No {@code files}: every file; else those alone, which the kubelet
   * refreshes as well. Not optional: the render writes the Secret before the Deployments.
   */
  private static Volume buildLendingVolume(Target t, String... files) {
    SecretVolumeSourceBuilder secret =
        new SecretVolumeSourceBuilder()
            .withSecretName(lendingSecretName(t.space().name(), t.airlock().name(), t.label()));
    for (String file : files) {
      secret.addNewItem().withKey(file).withPath(file).endItem();
    }
    return new VolumeBuilder().withName("lending").withSecret(secret.build()).build();
  }

  /** By the borrowing airlock, whatever order the view came in: the file and rules stay put. */
  private static List<LendingView.Lent> sortLent(LendingView lending) {
    return lending.lent().stream().sorted(Comparator.comparing(LendingView.Lent::airlock)).toList();
  }

  /** By the lending airlock, whatever order the view came in: the file and rules stay put. */
  private static List<LendingView.Borrowed> sortBorrowed(LendingView lending) {
    return lending.borrowed().stream()
        .sorted(Comparator.comparing(LendingView.Borrowed::airlock))
        .toList();
  }

  /** As Kubernetes holds a Secret's data. */
  private static String encode(String text) {
    return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
  }

  /**
   * The install's tool call limit and how many airlock pods of the version share it. A pod keeps no
   * count with its siblings, so each admits its share, {@code max(1, ⌊callsPerMinute / pods⌋)}, and
   * the version's pods together never pass the install's figure: the controller refuses a limit
   * below the replicas, where each pod's one call would add up to more.
   *
   * <p>The airlock pod of every chat version gets them, door or none: each serves the lending
   * entry, whose limit is the person's, one window with their calls through the door. Rendered for
   * the versions that lend alone, they would change the pod template, and so restart the pods, each
   * time a lending is made or withdrawn. They open no door: a pod opens one from its airlock's tool
   * callers alone. A connector's pod serves the entry, so it gets them too. A gateway serves
   * neither the door nor the entry and gets neither. The price: the airlock Deployments are {@code
   * Recreate}, so a new limit or a new replica count now restarts every chat version's airlock
   * pods, where before only the versions with a door restarted.
   */
  private List<EnvVar> buildToolCallLimitEnv() {
    return List.of(
        buildEnv(
            "AISOLATE_TOOLS_CALLS_PER_MINUTE", String.valueOf(settings.tools().callsPerMinute())),
        buildEnv("AISOLATE_TOOLS_PODS", String.valueOf(settings.airlockPods().replicas())));
  }

  /**
   * Without an ingest the pod prints its lines to stdout alone, in clear, and is told no mode. With
   * one, the install's mode beside it, sealed included, so a pod never falls back on a default of
   * its own.
   */
  private List<EnvVar> buildAuditEnv() {
    if (!settings.auditEnabled()) return List.of();
    ControllerProperties.Audit audit = settings.audit();
    return List.of(
        buildEnv("AISOLATE_AUDIT_URL", audit.url()),
        buildEnv("AISOLATE_AUDIT_TEXT", audit.text().json()),
        buildEnv("AISOLATE_AUDIT_TOKEN_FILE", AUDIT_TOKEN_DIR + "/" + AuditIngestToken.KEY),
        buildEnv("AISOLATE_AUDIT_BUFFER_DIR", AUDIT_BUFFER_DIR),
        buildEnv("AISOLATE_AUDIT_FAIL_CLOSED", String.valueOf(audit.failClosed())),
        buildEnv("AISOLATE_AUDIT_STDOUT", String.valueOf(audit.stdout())));
  }

  /**
   * The URL as the chart wrote it: the pod adds the endpoints' paths. None without the audit's
   * ingest token, which the pod calls them with; an airlock that keeps conversations then keeps
   * them in its pod's memory.
   */
  private List<EnvVar> buildConversationsEnv() {
    if (!settings.conversationsEnabled()) return List.of();
    return List.of(buildEnv("AISOLATE_CONVERSATIONS_URL", settings.conversations().url()));
  }

  /**
   * A gateway's limits, plain numbers of bytes: the largest request it takes, the largest answer it
   * relays, and its buffer of unsent lines, larger than an airlock's since a line holds a whole
   * request or answer.
   */
  private List<EnvVar> buildGatewayEnv() {
    ControllerProperties.Gateway gateway = settings.gateway();
    return List.of(
        buildEnv("AISOLATE_GATEWAY_MAX_REQUEST_BYTES", String.valueOf(gateway.maxRequestBytes())),
        buildEnv("AISOLATE_GATEWAY_MAX_ANSWER_BYTES", String.valueOf(gateway.maxAnswerBytes())),
        buildEnv("AISOLATE_AUDIT_BUFFER_MAX", String.valueOf(gateway.auditBufferBytes())));
  }

  /**
   * A connector's tool server, which its pod alone is given: its id, address and audience, the
   * identity provider's token endpoint when the install names one (else the pod reads it from the
   * issuer's discovery document), the client of the exchange when one is written (else the pod
   * takes AIsolate's own), that client's secret, and the largest answer the pod takes from the
   * server. The secret by reference alone, not optional: the pod reads it from the Secret the tool
   * server names at its start, so no object the controller writes holds it, and a pod without the
   * Secret does not start.
   */
  private List<EnvVar> buildConnectorEnv(Target t) {
    AirlockDocument.ToolServer toolServer = t.toolServer();
    List<EnvVar> env = new ArrayList<>();
    env.add(buildEnv("AISOLATE_CONNECTOR_TOOL_SERVER", toolServer.id()));
    env.add(buildEnv("AISOLATE_CONNECTOR_URL", toolServer.url()));
    env.add(buildEnv("AISOLATE_CONNECTOR_AUDIENCE", toolServer.audience()));
    if (notBlank(settings.identity().tokenUri())) {
      env.add(buildEnv("AISOLATE_CONNECTOR_TOKEN_URI", settings.identity().tokenUri()));
    }
    if (notBlank(toolServer.clientId())) {
      env.add(buildEnv("AISOLATE_CONNECTOR_CLIENT_ID", toolServer.clientId()));
    }
    env.add(
        buildSecretEnv(
            "AISOLATE_CONNECTOR_CLIENT_SECRET", toolServer.secretRef(), CLIENT_SECRET_KEY));
    env.add(
        buildEnv(
            "AISOLATE_CONNECTOR_MAX_ANSWER_BYTES",
            String.valueOf(settings.connectors().maxAnswerBytes())));
    return env;
  }

  private List<EnvVar> buildIdentityEnv() {
    List<EnvVar> env = new ArrayList<>();
    env.add(buildEnv("AISOLATE_ISSUER_URI", settings.identity().issuerUri()));
    if (notBlank(settings.identity().jwkSetUri())) {
      env.add(
          buildEnv(
              "SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWKSETURI",
              settings.identity().jwkSetUri()));
    }
    if (notBlank(settings.identity().rolesClaim())) {
      env.add(buildEnv("AISOLATE_ROLES_CLAIM", settings.identity().rolesClaim()));
    }
    return env;
  }

  private HasMetadata buildDeployment(
      String name,
      Map<String, String> labels,
      Map<String, String> selector,
      int replicas,
      PodSpec pod,
      String revision,
      Optional<OwnerReference> owner) {
    Map<String, String> podLabels = new TreeMap<>(labels);
    podLabels.put(MANAGED_BY, "controller");
    return new DeploymentBuilder()
        .withMetadata(buildMeta(name, labels, revision, owner))
        .withNewSpec()
        .withReplicas(replicas)
        .withNewStrategy()
        .withType("Recreate")
        .endStrategy()
        .withSelector(new LabelSelectorBuilder().withMatchLabels(new TreeMap<>(selector)).build())
        .withNewTemplate()
        .withNewMetadata()
        .withLabels(podLabels)
        .withAnnotations(revision == null ? Map.of() : Map.of(REVISION, revision))
        .endMetadata()
        .withSpec(pod)
        .endTemplate()
        .endSpec()
        .build();
  }

  private HasMetadata buildService(
      String name, List<ServicePort> ports, Map<String, String> selector, Target t) {
    return new ServiceBuilder()
        .withMetadata(buildMeta(name, selector, t.revision(), t.owner()))
        .withNewSpec()
        .withSelector(new TreeMap<>(selector))
        .withPorts(ports)
        .endSpec()
        .build();
  }

  /**
   * 8080, and for a chat version the lending port, where the pods of the airlocks it lends to call
   * it by this Service's name; the Ingress routes to 8080 alone. A connector's, the lending port
   * alone: no person asks it, so nothing calls its 8080.
   */
  private static List<ServicePort> buildAirlockServicePorts(Target t) {
    if (t.gateway()) {
      return List.of(buildServicePort("http", 8080));
    }
    if (t.connector()) {
      return List.of(buildServicePort("lending", LENDING_PORT));
    }
    return List.of(buildServicePort("http", 8080), buildServicePort("lending", LENDING_PORT));
  }

  private static ServicePort buildServicePort(String name, int port) {
    return new ServicePortBuilder()
        .withName(name)
        .withPort(port)
        .withTargetPort(new IntOrString(port))
        .withProtocol("TCP")
        .build();
  }

  private PodSpec buildPod(List<Container> containers, List<Volume> volumes, String runtimeClass) {
    PodSpecBuilder builder =
        new PodSpecBuilder()
            .withAutomountServiceAccountToken(false)
            .withNewSecurityContext()
            .withRunAsNonRoot(true)
            .withNewSeccompProfile()
            .withType("RuntimeDefault")
            .endSeccompProfile()
            .endSecurityContext()
            .withContainers(containers)
            .withVolumes(volumes);
    if (notBlank(runtimeClass)) builder.withRuntimeClassName(runtimeClass);
    ControllerProperties.Scheduling scheduling = settings.scheduling();
    if (!scheduling.nodeSelector().isEmpty()) {
      builder.withNodeSelector(new TreeMap<>(scheduling.nodeSelector()));
    }
    if (!scheduling.tolerations().isEmpty()) {
      builder.withTolerations(scheduling.tolerations().stream().map(Renderer::toleration).toList());
    }
    return builder.build();
  }

  private static Toleration toleration(ControllerProperties.Toleration t) {
    return new TolerationBuilder()
        .withKey(t.key())
        .withOperator(t.operator())
        .withValue(t.value())
        .withEffect(t.effect())
        .withTolerationSeconds(t.tolerationSeconds())
        .build();
  }

  /**
   * {@code more}: ports between {@code http} and {@code management}. {@code resources} null: none
   * rendered.
   */
  private Container buildContainer(
      String name,
      String image,
      int port,
      List<ContainerPort> more,
      ControllerProperties.Resources resources,
      List<EnvVar> env,
      List<VolumeMount> mounts) {
    ContainerBuilder container =
        new ContainerBuilder()
            .withName(name)
            .withImage(image)
            .withImagePullPolicy(settings.images().pullPolicy())
            .withEnv(env);
    if (resources != null) {
      container
          .withNewResources()
          .withRequests(quantities(resources.requests()))
          .withLimits(quantities(resources.limits()))
          .endResources();
    }
    return container
        .addNewPort()
        .withContainerPort(port)
        .withName("http")
        .endPort()
        .addAllToPorts(more)
        .addNewPort()
        .withContainerPort(MANAGEMENT_PORT)
        .withName("management")
        .endPort()
        .withNewReadinessProbe()
        .withNewHttpGet()
        .withPath("/actuator/health/readiness")
        .withPort(new IntOrString(MANAGEMENT_PORT))
        .endHttpGet()
        .withInitialDelaySeconds(10)
        .withPeriodSeconds(5)
        .withFailureThreshold(30)
        .endReadinessProbe()
        .withNewLivenessProbe()
        .withNewHttpGet()
        .withPath("/actuator/health/liveness")
        .withPort(new IntOrString(MANAGEMENT_PORT))
        .endHttpGet()
        .withInitialDelaySeconds(60)
        .withPeriodSeconds(10)
        .endLivenessProbe()
        .withNewSecurityContext()
        .withAllowPrivilegeEscalation(false)
        .withReadOnlyRootFilesystem(true)
        .withNewCapabilities()
        .withDrop("ALL")
        .endCapabilities()
        .endSecurityContext()
        .withVolumeMounts(mounts)
        .build();
  }

  private ObjectMeta buildMeta(
      String name, Map<String, String> labels, String revision, Optional<OwnerReference> owner) {
    Map<String, String> all = new TreeMap<>(labels);
    all.put(MANAGED_BY, "controller");
    if (revision != null) all.put(REVISION, revision);
    ObjectMetaBuilder builder =
        new ObjectMetaBuilder().withName(name).withNamespace(settings.namespace()).withLabels(all);
    owner.ifPresent(builder::withOwnerReferences);
    return builder.build();
  }

  private static Volume buildConfigVolume(Target t) {
    return new VolumeBuilder()
        .withName("config")
        .withNewConfigMap()
        .withName(configMapName(t.space().name(), t.airlock().name(), t.label()))
        .endConfigMap()
        .build();
  }

  /** Optional: a pod starts before the controller's first pass has written it. */
  private static Volume buildDiscoveryVolume() {
    return new VolumeBuilder()
        .withName("discovery")
        .withNewConfigMap()
        .withName(DISCOVERY)
        .withOptional(true)
        .endConfigMap()
        .build();
  }

  /** Capped: a pod filling its node's disk would evict other spaces' pods. */
  private static Volume buildEmptyDir(String name) {
    return buildEmptyDir(name, TMP_SIZE_LIMIT);
  }

  private static Volume buildEmptyDir(String name, String sizeLimit) {
    return new VolumeBuilder()
        .withName(name)
        .withNewEmptyDir()
        .withSizeLimit(new Quantity(sizeLimit))
        .endEmptyDir()
        .build();
  }

  private static Map<String, Quantity> quantities(Map<String, String> values) {
    Map<String, Quantity> sorted = new TreeMap<>();
    values.forEach((resource, amount) -> sorted.put(resource, new Quantity(amount)));
    return sorted;
  }

  private static VolumeMount buildMount(String name, String path, boolean readOnly) {
    return new VolumeMountBuilder()
        .withName(name)
        .withMountPath(path)
        .withReadOnly(readOnly)
        .build();
  }

  private static EnvVar buildEnv(String name, String value) {
    return new EnvVarBuilder().withName(name).withValue(value).build();
  }

  private static EnvVar buildSecretEnv(String name, String secret, String key) {
    return new EnvVarBuilder()
        .withName(name)
        .withNewValueFrom()
        .withNewSecretKeyRef(key, secret, false)
        .endValueFrom()
        .build();
  }

  private static boolean notBlank(String s) {
    return s != null && !s.isBlank();
  }
}
