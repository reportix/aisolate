package com.reportix.aisolate.controller.render;

import com.reportix.aisolate.config.AuditText;
import com.reportix.aisolate.config.BedrockModels;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The installation-level part of what the controller renders: what the chart decided at install
 * time and no document carries. Bound from {@code /etc/aisolate/settings.yaml} (the chart's
 * ConfigMap) under {@code aisolate.controller}.
 *
 * @param namespace the one namespace watched and rendered into
 * @param ingress the host and class every airlock route is rendered under
 * @param images the data-plane images, a Java and a Python pair, by digest in production
 * @param identity the identity provider as the pods validate tokens against it
 * @param egress the cluster's DNS and ingress peers, the hosts the admin allows, the egress proxy
 * @param airlockPods replicas and the optional runtime class of every airlock pod
 * @param corsAllowedOrigins the browser origins an airlock pod answers (the chat's host)
 * @param observability where the airlock and tool server pods send their traces
 * @param resources the requests and limits of every airlock pod and every MCP server; none rendered
 *     when absent
 * @param audit where the airlock pods hand their audit lines over; none without the AIsolate UI
 * @param code where an airlock's pods fetch its code; none without the AIsolate UI
 * @param conversations where the airlock pods keep the conversations of an airlock that keeps them;
 *     none without the AIsolate UI
 * @param scheduling the chart's {@code platform.scheduling}, a nodeSelector and tolerations on
 *     every pod rendered; none: the scheduler's choice
 * @param llms the chart's {@code platform.llms}, by provider: the Bedrock models a version may see,
 *     whether defined on the Global, a space, an airlock or the version
 * @param gateway the chart's {@code platform.gateway}, the limits of every gateway's pod; absent:
 *     the defaults
 * @param tools the chart's {@code platform.tools}: how many calls a person may make through a
 *     version's door and its lending entry to its tools, at least {@code airlockPods.replicas}; the
 *     default when absent
 * @param lending the chart's {@code platform.lending}: from how many airlocks a version may borrow
 *     tools; the default when absent
 * @param connectors the chart's {@code platform.connectors}: what a connector's pod takes from its
 *     tool server; the default when absent
 */
@ConfigurationProperties("aisolate.controller")
public record ControllerProperties(
    String namespace,
    Ingress ingress,
    Images images,
    Identity identity,
    Egress egress,
    AirlockPods airlockPods,
    String corsAllowedOrigins,
    Observability observability,
    PodResources resources,
    Audit audit,
    Code code,
    Conversations conversations,
    Scheduling scheduling,
    Llms llms,
    Gateway gateway,
    @DefaultValue Tools tools,
    @DefaultValue Lending lending,
    @DefaultValue Connectors connectors) {

  public ControllerProperties {
    scheduling = scheduling == null ? new Scheduling(null, null) : scheduling;
    llms = llms == null ? new Llms(null) : llms;
    gateway = gateway == null ? new Gateway(null, null, null) : gateway;
    // Each airlock pod of a version admits its share of the limit and at least one call: with
    // fewer calls than pods, the pods together would admit more than the figure the refusal names
    if (tools != null && airlockPods != null && tools.callsPerMinute() < airlockPods.replicas()) {
      throw new IllegalArgumentException(
          "platform.tools.callsPerMinute is at least platform.airlock.replicas, "
              + airlockPods.replicas()
              + ", not "
              + tools.callsPerMinute());
    }
  }

  /**
   * @param url the backend's ingest, in the cluster; blank: no backend (headless), stdout alone
   * @param ingestKey the install's key each airlock's token derives from, from the chart's Secret
   * @param failClosed an airlock pod refuses new questions while its buffer of unsent lines is full
   * @param stdout each line printed to the pod's stdout too
   * @param text the chart's {@code platform.audit.text}: whether the pods with an ingest seal their
   *     lines' text, {@code SEALED} when none is given
   */
  public record Audit(
      String url, String ingestKey, boolean failClosed, boolean stdout, AuditText text) {

    public Audit {
      text = text == null ? AuditText.SEALED : text;
    }

    /**
     * The setting as written, read by {@link AuditText#of}: none or blank is sealed, so a chart
     * from before the setting renders sealing pods; any value but the two stops the controller at
     * start rather than render a mode it guessed.
     */
    @ConstructorBinding
    public Audit(String url, String ingestKey, boolean failClosed, boolean stdout, String text) {
      this(url, ingestKey, failClosed, stdout, AuditText.of(text));
    }

    public boolean enabled() {
      return url != null && !url.isBlank() && ingestKey != null && !ingestKey.isBlank();
    }
  }

  public boolean auditEnabled() {
    return audit != null && audit.enabled();
  }

  /**
   * @param url the backend's code endpoint in the cluster, {@code http://backend.<ns>.svc:8085/v1/
   *     code}; blank: no backend (headless), and an airlock with code cannot start
   */
  public record Code(String url) {}

  /** Each airlock's code token derives from the audit's ingest key: one install key. */
  public boolean codeEnabled() {
    return code != null
        && code.url() != null
        && !code.url().isBlank()
        && audit != null
        && audit.ingestKey() != null
        && !audit.ingestKey().isBlank();
  }

  /**
   * @param url the backend's conversation endpoints in the cluster, as a pod calls them: the pod
   *     adds {@code /open} and {@code /exchanges} to it, so {@code
   *     http://backend.<ns>.svc:8085/v1/conversations}, on the ingest port the airlock pod reaches
   *     for its audit lines; null or blank: no backend (headless), and an airlock that keeps
   *     conversations keeps them in its pod's memory
   */
  public record Conversations(String url) {}

  /**
   * The airlock pods keep conversations at the backend: a URL, and the audit's ingest, whose token
   * authorises the pods' calls there. A pod given the URL without that token does not start, so a
   * URL without the audit is no error and reaches no pod.
   */
  public boolean conversationsEnabled() {
    return conversations != null
        && conversations.url() != null
        && !conversations.url().isBlank()
        && auditEnabled();
  }

  /** The OTLP/HTTP base URL the pods send traces to; blank when they send none. */
  public String otlpEndpoint() {
    return observability == null || observability.otlpEndpoint() == null
        ? ""
        : observability.otlpEndpoint().strip();
  }

  public record Ingress(String host, String className, String publicUrl) {}

  /**
   * The airlock and tool server images of each language an airlock's code may be in.
   *
   * @param allowTags the chart's escape hatch for clusters that build their own images; off, a
   *     reference without a digest refuses to bind, so what runs is what was pinned
   */
  public record Images(
      String airlock,
      String toolServer,
      String airlockPython,
      String toolServerPython,
      String pullPolicy,
      boolean allowTags) {

    public Images {
      if (!allowTags) {
        for (String image : List.of(airlock, toolServer, airlockPython, toolServerPython)) {
          if (!image.contains("@sha256:")) {
            throw new IllegalArgumentException(
                "the image "
                    + image
                    + " has no digest: pin it as repository@sha256:... or set allowTags");
          }
        }
      }
    }

    public String airlock(boolean python) {
      return python ? airlockPython : airlock;
    }

    public String toolServer(boolean python) {
      return python ? toolServerPython : toolServer;
    }
  }

  /**
   * @param rolesClaim where the tokens carry the roles the rules name; blank: the pods' default,
   *     {@code realm_access.roles}
   * @param egress a NetworkPolicy peer map (namespaceSelector/podSelector/cidr/port)
   * @param tokenUri the chart's {@code platform.identity.tokenUri}: where a connector's pod
   *     exchanges a person's token, given to that pod alone. The issuer's discovery document may
   *     name an endpoint the pod cannot reach (Keycloak names its public one even when asked
   *     through its Service); null or blank: the pod reads it from that document
   */
  public record Identity(
      String issuerUri,
      String jwkSetUri,
      String rolesClaim,
      Map<String, Object> egress,
      String tokenUri) {

    // With a second constructor the binder no longer deduces which one the settings fill
    @ConstructorBinding
    public Identity {
      Peers.check(egress, "identity.egress", true);
    }

    /** An identity provider whose token endpoint the connectors' pods discover. */
    public Identity(
        String issuerUri, String jwkSetUri, String rolesClaim, Map<String, Object> egress) {
      this(issuerUri, jwkSetUri, rolesClaim, egress, null);
    }
  }

  /**
   * @param hosts each host an airlock's URL may name, to its NetworkPolicy peer; the chart writes
   *     the keys as {@code "[<host>]"} so their dots survive the binding
   */
  public record Egress(
      Map<String, Object> dns,
      Map<String, Object> ingressFrom,
      Map<String, Map<String, Object>> hosts,
      Proxy proxy) {
    public Egress {
      hosts = hosts == null ? Map.of() : Map.copyOf(hosts);
      Peers.check(dns, "egress.dns", true);
      Peers.check(ingressFrom, "egress.ingressFrom", false); // the pods' own port
      hosts.forEach((host, peer) -> Peers.check(peer, "egress.hosts[" + host + "]", true));
    }

    /** A host the egress proxy reaches for the pods: no peer of its own. */
    public boolean proxies(String host) {
      return proxy != null && proxy.enabled() && proxy.domains().contains(host);
    }
  }

  /** {@code domains}: the exact host names the proxy lets through. */
  public record Proxy(boolean enabled, String host, int port, List<String> domains) {
    public Proxy {
      domains = domains == null ? List.of() : List.copyOf(domains);
    }
  }

  public record AirlockPods(int replicas, String runtimeClassName) {}

  /** {@code otlpEndpoint}: its host must be in {@code egress.hosts} or proxied. */
  public record Observability(String otlpEndpoint) {}

  public record PodResources(Resources airlock, Resources toolServer) {}

  /**
   * Kubernetes quantities by resource name: {@code cpu}, {@code memory}, {@code ephemeral-storage}.
   */
  public record Resources(Map<String, String> requests, Map<String, String> limits) {
    public Resources {
      requests = requests == null ? Map.of() : Map.copyOf(requests);
      limits = limits == null ? Map.of() : Map.copyOf(limits);
    }
  }

  /** On a cluster whose node pools are tainted, both; without them the pods stay Pending. */
  public record Scheduling(Map<String, String> nodeSelector, List<Toleration> tolerations) {
    public Scheduling {
      nodeSelector = nodeSelector == null ? Map.of() : Map.copyOf(nodeSelector);
      tolerations = tolerations == null ? List.of() : List.copyOf(tolerations);
    }
  }

  public record Llms(Bedrock bedrock) {
    public Llms {
      bedrock = bedrock == null ? new Bedrock(BedrockModels.CrossRegion.ANY) : bedrock;
    }
  }

  /**
   * @param crossRegion the chart's {@code platform.llms.bedrock.crossRegion}, which judges every
   *     Bedrock model a version sees, whether defined on the Global, a space, an airlock or the
   *     version: {@code any} (also when absent), {@code geography} or {@code none}. A version that
   *     sees a Bedrock model it does not admit is held back, and a global one is left out of every
   *     catalog
   */
  public record Bedrock(BedrockModels.CrossRegion crossRegion) {
    public Bedrock {
      crossRegion = crossRegion == null ? BedrockModels.CrossRegion.ANY : crossRegion;
    }

    /**
     * The setting as written, read exactly ({@link BedrockModels.CrossRegion#of}): Spring's own
     * conversion to the enum is lenient, so a blank value would bind as absent, which admits every
     * model, and {@code GEOGRAPHY} or {@code Geo-graphy} would bind. Any value but the three, blank
     * included, refuses to bind and the controller does not start.
     */
    @ConstructorBinding
    public Bedrock(String crossRegion) {
      this(crossRegion == null ? null : BedrockModels.CrossRegion.of(crossRegion));
    }
  }

  /**
   * What a gateway's pod is held to, in bytes: the chart's {@code platform.gateway}. A value the
   * settings leave out takes its default, so an install whose settings predate gateways keeps
   * working.
   *
   * @param maxRequestBytes the largest request body a gateway takes
   * @param maxAnswerBytes the largest answer it relays
   * @param auditBufferBytes its pod's buffer of unsent audit lines: a line holds a whole request or
   *     answer, so it is larger than an airlock's 64 MB
   */
  public record Gateway(long maxRequestBytes, long maxAnswerBytes, long auditBufferBytes) {

    public static final long DEFAULT_MAX_REQUEST_BYTES = 1_048_576;
    public static final long DEFAULT_MAX_ANSWER_BYTES = 1_048_576;
    public static final long DEFAULT_AUDIT_BUFFER_BYTES = 268_435_456;

    public Gateway {
      atLeastOne("maxRequestBytes", maxRequestBytes);
      atLeastOne("maxAnswerBytes", maxAnswerBytes);
      atLeastOne("auditBufferBytes", auditBufferBytes);
    }

    /** As the settings bind it: each value left out takes its default. */
    @ConstructorBinding
    public Gateway(Long maxRequestBytes, Long maxAnswerBytes, Long auditBufferBytes) {
      this(
          maxRequestBytes == null ? DEFAULT_MAX_REQUEST_BYTES : maxRequestBytes,
          maxAnswerBytes == null ? DEFAULT_MAX_ANSWER_BYTES : maxAnswerBytes,
          auditBufferBytes == null ? DEFAULT_AUDIT_BUFFER_BYTES : auditBufferBytes);
    }

    /**
     * The size limit of the emptyDir the buffer is kept in, in bytes: the buffer's bound and,
     * beyond it, room for what admitted calls still write once it is full, which failing closed the
     * pod keeps: half the buffer, as an airlock's 96Mi is to its 64 MB, or {@value #LINES_BEYOND}
     * of the largest lines the backend takes, whichever is more. At a small buffer half of it holds
     * less than one call's two lines, and an emptyDir past its limit gets the pod evicted, its
     * buffered lines lost with it.
     */
    public long auditBufferSizeLimit() {
      return auditBufferBytes + Math.max(auditBufferBytes / 2, LINES_BEYOND * largestLine());
    }

    /** Four calls admitted as the buffer filled, each its request line and its answer line. */
    static final int LINES_BEYOND = 8;

    /**
     * The largest line the backend takes for these limits, as its {@code AuditService.maxLine}
     * computes it: base64 of the larger part with its 16-byte tag, 64 KiB for the readable part,
     * and never below 1 MiB.
     */
    long largestLine() {
      long part = Math.max(maxRequestBytes, maxAnswerBytes) + 16;
      return Math.max(1024 * 1024, 4 * Math.ceilDiv(part, 3) + 65536);
    }

    // Below one byte a gateway would refuse every request, cut every answer or keep no line.
    private static void atLeastOne(String key, long value) {
      if (value < 1) {
        throw new IllegalArgumentException(
            "platform.gateway." + key + " must be at least 1, not " + value);
      }
    }
  }

  /**
   * @param callsPerMinute the chart's {@code platform.tools.callsPerMinute}: the calls a person may
   *     make through a version's door in any 60 seconds, which that version's airlock pods share,
   *     and through its lending entry in the same window, so every chat version's airlock pods are
   *     told it, door or none
   */
  public record Tools(@DefaultValue("30") int callsPerMinute) {
    public Tools {
      // Every airlock pod refuses to start on such a limit: the controller refuses it first, so no
      // version is rolled out to pods that cannot run
      if (callsPerMinute < 1) {
        throw new IllegalArgumentException(
            "platform.tools.callsPerMinute is at least 1, not " + callsPerMinute);
      }
    }
  }

  /**
   * @param maxAirlocks the chart's {@code platform.lending.maxAirlocks}: how many airlocks one
   *     version may borrow tools from; the tools of the airlocks past it are left out of the
   *     version
   */
  public record Lending(@DefaultValue("8") int maxAirlocks) {
    public Lending {
      // Below one every borrowed tool of every version would be left out: the controller refuses
      // the setting at start rather than run an install that lends nothing
      if (maxAirlocks < 1) {
        throw new IllegalArgumentException(
            "platform.lending.maxAirlocks is at least 1, not " + maxAirlocks);
      }
    }
  }

  /**
   * @param maxAnswerBytes the chart's {@code platform.connectors.maxAnswerBytes}: the largest
   *     answer a connector's pod takes from its tool server, in bytes; past it the call fails as
   *     too large
   */
  public record Connectors(@DefaultValue("262144") long maxAnswerBytes) {
    public Connectors {
      // Below one byte every answer would be too large and every call through every connector
      // would fail: the controller refuses the setting at start rather than run such an install
      if (maxAnswerBytes < 1) {
        throw new IllegalArgumentException(
            "platform.connectors.maxAnswerBytes is at least 1, not " + maxAnswerBytes);
      }
    }
  }

  /** A Kubernetes toleration as the chart writes it; absent fields stay absent. */
  public record Toleration(
      String key, String operator, String value, String effect, Long tolerationSeconds) {}
}
