package com.reportix.aisolate.controller.support;

import com.reportix.aisolate.config.AuditText;
import com.reportix.aisolate.config.BedrockModels;
import com.reportix.aisolate.controller.render.ControllerProperties;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * An installation's settings as the chart writes them, for every controller test: the model on the
 * model host, the HR database and the trace collector mapped to peers, a hosted model and Bedrock
 * in one Region behind the egress proxy, Bedrock held to model ids and geography profiles, and the
 * chart's default tool call, lending and connector answer limits. No {@code platform.gateway}, as
 * the chart writes none yet: its defaults apply.
 */
public final class TestSettings {

  public static final String PROXIED_HOST = "models.example.com";

  public static final String BEDROCK_HOST = "bedrock-runtime.eu-central-1.amazonaws.com";

  public static final ControllerProperties SETTINGS =
      new ControllerProperties(
          "aisolate",
          new ControllerProperties.Ingress(
              "aisolate.localtest.me", "nginx", "http://aisolate.localtest.me"),
          new ControllerProperties.Images(
              "aisolate/airlock:dev",
              "aisolate/tool-server:dev",
              "aisolate/airlock-python:dev",
              "aisolate/tool-server-python:dev",
              "Never",
              true),
          new ControllerProperties.Identity(
              "http://keycloak.localtest.me/realms/acme",
              "http://keycloak.aisolate-dev.svc:8080/realms/acme/protocol/openid-connect/certs",
              "org.roles",
              Map.of(
                  "namespaceSelector", Map.of("kubernetes.io/metadata.name", "aisolate-dev"),
                  "podSelector", Map.of("app", "keycloak"),
                  "port", 8080)),
          new ControllerProperties.Egress(
              Map.of(
                  "namespaceSelector", Map.of("kubernetes.io/metadata.name", "kube-system"),
                  "podSelector", Map.of("k8s-app", "kube-dns"),
                  "port", 53),
              Map.of("namespaceSelector", Map.of("kubernetes.io/metadata.name", "ingress-nginx")),
              Map.of(
                  "host.minikube.internal",
                  Map.of("cidr", "192.168.49.1/32", "port", 11434),
                  "acme-db.aisolate.svc",
                  Map.of("podSelector", Map.of("app", "acme-db"), "port", 5432),
                  "tempo.aisolate-monitoring.svc",
                  Map.of(
                      "namespaceSelector",
                      Map.of("kubernetes.io/metadata.name", "aisolate-monitoring"),
                      "podSelector",
                      Map.of("app", "tempo"),
                      "port",
                      4318)),
              new ControllerProperties.Proxy(
                  true, "egress", 3128, List.of(PROXIED_HOST, BEDROCK_HOST))),
          new ControllerProperties.AirlockPods(1, ""),
          "http://chat.localtest.me",
          new ControllerProperties.Observability("http://tempo.aisolate-monitoring.svc:4318"),
          new ControllerProperties.PodResources(
              new ControllerProperties.Resources(
                  Map.of("cpu", "250m", "memory", "768Mi", "ephemeral-storage", "256Mi"),
                  Map.of("cpu", "2", "memory", "1536Mi", "ephemeral-storage", "1Gi")),
              new ControllerProperties.Resources(
                  Map.of("cpu", "100m", "memory", "512Mi", "ephemeral-storage", "128Mi"),
                  Map.of("cpu", "1", "memory", "1Gi", "ephemeral-storage", "512Mi"))),
          new ControllerProperties.Audit(
              "http://backend.aisolate.svc:8085/v1/audit/events",
              "test-ingest-key",
              true,
              true,
              AuditText.SEALED),
          new ControllerProperties.Code("http://backend.aisolate.svc:8085/v1/code"),
          new ControllerProperties.Conversations(
              "http://backend.aisolate.svc:8085/v1/conversations"),
          new ControllerProperties.Scheduling(Map.of(), List.of()),
          new ControllerProperties.Llms(
              new ControllerProperties.Bedrock(BedrockModels.CrossRegion.GEOGRAPHY)),
          null,
          new ControllerProperties.Tools(30),
          new ControllerProperties.Lending(8),
          new ControllerProperties.Connectors(262144));

  /** The same installation with the egress proxy on or off. */
  public static ControllerProperties withProxy(ControllerProperties s, boolean enabled) {
    ControllerProperties.Proxy proxy = s.egress().proxy();
    return new ControllerProperties(
        s.namespace(),
        s.ingress(),
        s.images(),
        s.identity(),
        new ControllerProperties.Egress(
            s.egress().dns(),
            s.egress().ingressFrom(),
            s.egress().hosts(),
            new ControllerProperties.Proxy(enabled, proxy.host(), proxy.port(), proxy.domains())),
        s.airlockPods(),
        s.corsAllowedOrigins(),
        s.observability(),
        s.resources(),
        s.audit(),
        s.code(),
        s.conversations(),
        s.scheduling(),
        s.llms(),
        s.gateway(),
        s.tools(),
        s.lending(),
        s.connectors());
  }

  /** The same installation with its egress proxy letting {@code domains} through, and no other. */
  public static ControllerProperties withProxyDomains(
      ControllerProperties s, List<String> domains) {
    ControllerProperties.Proxy proxy = s.egress().proxy();
    return new ControllerProperties(
        s.namespace(),
        s.ingress(),
        s.images(),
        s.identity(),
        new ControllerProperties.Egress(
            s.egress().dns(),
            s.egress().ingressFrom(),
            s.egress().hosts(),
            new ControllerProperties.Proxy(proxy.enabled(), proxy.host(), proxy.port(), domains)),
        s.airlockPods(),
        s.corsAllowedOrigins(),
        s.observability(),
        s.resources(),
        s.audit(),
        s.code(),
        s.conversations(),
        s.scheduling(),
        s.llms(),
        s.gateway(),
        s.tools(),
        s.lending(),
        s.connectors());
  }

  /** The same installation with {@code host} mapped to {@code peer}, beside its other hosts. */
  public static ControllerProperties withEgressHost(
      ControllerProperties s, String host, Map<String, Object> peer) {
    Map<String, Map<String, Object>> hosts = new HashMap<>(s.egress().hosts());
    hosts.put(host, peer);
    return new ControllerProperties(
        s.namespace(),
        s.ingress(),
        s.images(),
        s.identity(),
        new ControllerProperties.Egress(
            s.egress().dns(), s.egress().ingressFrom(), hosts, s.egress().proxy()),
        s.airlockPods(),
        s.corsAllowedOrigins(),
        s.observability(),
        s.resources(),
        s.audit(),
        s.code(),
        s.conversations(),
        s.scheduling(),
        s.llms(),
        s.gateway(),
        s.tools(),
        s.lending(),
        s.connectors());
  }

  /**
   * The same installation with {@code tokenUri} as its identity provider's token endpoint; null or
   * blank, as a settings.yaml without {@code identity.tokenUri} binds it, for none.
   */
  public static ControllerProperties withTokenUri(ControllerProperties s, String tokenUri) {
    ControllerProperties.Identity identity = s.identity();
    return new ControllerProperties(
        s.namespace(),
        s.ingress(),
        s.images(),
        new ControllerProperties.Identity(
            identity.issuerUri(),
            identity.jwkSetUri(),
            identity.rolesClaim(),
            identity.egress(),
            tokenUri),
        s.egress(),
        s.airlockPods(),
        s.corsAllowedOrigins(),
        s.observability(),
        s.resources(),
        s.audit(),
        s.code(),
        s.conversations(),
        s.scheduling(),
        s.llms(),
        s.gateway(),
        s.tools(),
        s.lending(),
        s.connectors());
  }

  /** The same installation sending its traces to {@code endpoint}; blank for nowhere. */
  public static ControllerProperties withOtlpEndpoint(ControllerProperties s, String endpoint) {
    return new ControllerProperties(
        s.namespace(),
        s.ingress(),
        s.images(),
        s.identity(),
        s.egress(),
        s.airlockPods(),
        s.corsAllowedOrigins(),
        new ControllerProperties.Observability(endpoint),
        s.resources(),
        s.audit(),
        s.code(),
        s.conversations(),
        s.scheduling(),
        s.llms(),
        s.gateway(),
        s.tools(),
        s.lending(),
        s.connectors());
  }

  /** The same installation with every pod the controller renders under {@code runtimeClass}. */
  public static ControllerProperties withRuntimeClass(ControllerProperties s, String runtimeClass) {
    return new ControllerProperties(
        s.namespace(),
        s.ingress(),
        s.images(),
        s.identity(),
        s.egress(),
        new ControllerProperties.AirlockPods(s.airlockPods().replicas(), runtimeClass),
        s.corsAllowedOrigins(),
        s.observability(),
        s.resources(),
        s.audit(),
        s.code(),
        s.conversations(),
        s.scheduling(),
        s.llms(),
        s.gateway(),
        s.tools(),
        s.lending(),
        s.connectors());
  }

  /**
   * The same installation without the AIsolate UI's backend: no audit ingest, no code to fetch, no
   * conversations kept there.
   */
  public static ControllerProperties withoutAuditIngest(ControllerProperties s) {
    return new ControllerProperties(
        s.namespace(),
        s.ingress(),
        s.images(),
        s.identity(),
        s.egress(),
        s.airlockPods(),
        s.corsAllowedOrigins(),
        s.observability(),
        s.resources(),
        new ControllerProperties.Audit("", "", true, true, s.audit().text()),
        new ControllerProperties.Code(""),
        new ControllerProperties.Conversations(""),
        s.scheduling(),
        s.llms(),
        s.gateway(),
        s.tools(),
        s.lending(),
        s.connectors());
  }

  /** The same installation with {@code text} as its {@code platform.audit.text}. */
  public static ControllerProperties withAuditText(ControllerProperties s, AuditText text) {
    ControllerProperties.Audit audit = s.audit();
    return new ControllerProperties(
        s.namespace(),
        s.ingress(),
        s.images(),
        s.identity(),
        s.egress(),
        s.airlockPods(),
        s.corsAllowedOrigins(),
        s.observability(),
        s.resources(),
        new ControllerProperties.Audit(
            audit.url(), audit.ingestKey(), audit.failClosed(), audit.stdout(), text),
        s.code(),
        s.conversations(),
        s.scheduling(),
        s.llms(),
        s.gateway(),
        s.tools(),
        s.lending(),
        s.connectors());
  }

  /**
   * The same installation with {@code conversations} as its setting; null, as a settings.yaml
   * without the key binds it.
   */
  public static ControllerProperties withConversations(
      ControllerProperties s, ControllerProperties.Conversations conversations) {
    return new ControllerProperties(
        s.namespace(),
        s.ingress(),
        s.images(),
        s.identity(),
        s.egress(),
        s.airlockPods(),
        s.corsAllowedOrigins(),
        s.observability(),
        s.resources(),
        s.audit(),
        s.code(),
        conversations,
        s.scheduling(),
        s.llms(),
        s.gateway(),
        s.tools(),
        s.lending(),
        s.connectors());
  }

  /**
   * The same installation with every pod the controller renders scheduled as {@code scheduling}.
   */
  public static ControllerProperties withScheduling(
      ControllerProperties s, ControllerProperties.Scheduling scheduling) {
    return new ControllerProperties(
        s.namespace(),
        s.ingress(),
        s.images(),
        s.identity(),
        s.egress(),
        s.airlockPods(),
        s.corsAllowedOrigins(),
        s.observability(),
        s.resources(),
        s.audit(),
        s.code(),
        s.conversations(),
        scheduling,
        s.llms(),
        s.gateway(),
        s.tools(),
        s.lending(),
        s.connectors());
  }

  /** The same installation with {@code gateway} as its {@code platform.gateway}. */
  public static ControllerProperties withGateway(
      ControllerProperties s, ControllerProperties.Gateway gateway) {
    return new ControllerProperties(
        s.namespace(),
        s.ingress(),
        s.images(),
        s.identity(),
        s.egress(),
        s.airlockPods(),
        s.corsAllowedOrigins(),
        s.observability(),
        s.resources(),
        s.audit(),
        s.code(),
        s.conversations(),
        s.scheduling(),
        s.llms(),
        gateway,
        s.tools(),
        s.lending(),
        s.connectors());
  }

  /**
   * The same installation with {@code callsPerMinute} as its tool call limit and {@code replicas}
   * airlock pods for each version.
   */
  public static ControllerProperties withToolCallLimit(
      ControllerProperties s, int callsPerMinute, int replicas) {
    return new ControllerProperties(
        s.namespace(),
        s.ingress(),
        s.images(),
        s.identity(),
        s.egress(),
        new ControllerProperties.AirlockPods(replicas, s.airlockPods().runtimeClassName()),
        s.corsAllowedOrigins(),
        s.observability(),
        s.resources(),
        s.audit(),
        s.code(),
        s.conversations(),
        s.scheduling(),
        s.llms(),
        s.gateway(),
        new ControllerProperties.Tools(callsPerMinute),
        s.lending(),
        s.connectors());
  }

  /** The same installation letting a version borrow from {@code maxAirlocks} airlocks at most. */
  public static ControllerProperties withMaxLendingAirlocks(
      ControllerProperties s, int maxAirlocks) {
    return new ControllerProperties(
        s.namespace(),
        s.ingress(),
        s.images(),
        s.identity(),
        s.egress(),
        s.airlockPods(),
        s.corsAllowedOrigins(),
        s.observability(),
        s.resources(),
        s.audit(),
        s.code(),
        s.conversations(),
        s.scheduling(),
        s.llms(),
        s.gateway(),
        s.tools(),
        new ControllerProperties.Lending(maxAirlocks),
        s.connectors());
  }

  private TestSettings() {}
}
