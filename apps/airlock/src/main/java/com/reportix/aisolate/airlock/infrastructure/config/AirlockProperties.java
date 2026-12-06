package com.reportix.aisolate.airlock.infrastructure.config;

import com.reportix.aisolate.config.DataSourceLogin;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * The pod's own settings ({@code aisolate.*}); what it says to callers is {@link
 * com.reportix.aisolate.identity.IdentityProperties}.
 *
 * @param exchange limits that keep one chat exchange bounded
 * @param config where the documents this pod serves are mounted (empty with a discovery mount: a
 *     discovery pod, which serves none), the revision the controller computed for them (empty: the
 *     hash of the files as read), and where every space's airlocks are mounted for discovery
 *     (empty: discovery lists this pod's own)
 * @param airlock the one airlock this process serves; every other id is 404
 * @param version the one version of it this process serves; every other label is 404
 * @param toolServer the MCP server the controller rendered for this version
 * @param datasource the version's data sources as the controller renders them; a handler reaches
 *     one by id
 * @param audit where the audit lines go besides stdout
 * @param conversations where an airlock that keeps conversations keeps them
 * @param gateway what a gateway's pod is held to; a chat version's pod reads none of it
 * @param tools the door to the version's tools: how many calls a person may make through it
 * @param lending what the version lends to other airlocks, and the port it serves them on
 */
@ConfigurationProperties("aisolate")
public record AirlockProperties(
    @DefaultValue Exchange exchange,
    @DefaultValue Config config,
    String airlock,
    String version,
    @DefaultValue ToolServer toolServer,
    @DefaultValue List<DataSourceLogin> datasource,
    @DefaultValue Audit audit,
    @DefaultValue Conversations conversations,
    @DefaultValue Gateway gateway,
    @DefaultValue Tools tools,
    @DefaultValue Lending lending) {

  /**
   * @param dir where the controller mounts the version's lent.json, read at each request; blank (a
   *     gateway's pod, which the controller gives none): the pod opens no lending port
   * @param port the lending port, which a borrowing airlock's pod reaches and no Ingress does
   */
  public record Lending(String dir, @DefaultValue("8082") int port) {}

  /**
   * The controller renders both as plain numbers of bytes, from the chart's {@code
   * platform.gateway}.
   *
   * @param maxRequestBytes the largest request body a gateway takes: past it, 413 and no model
   *     reached
   * @param maxAnswerBytes the largest answer it relays: past it, the answer is cut
   */
  public record Gateway(
      @DefaultValue("1048576") long maxRequestBytes, @DefaultValue("1048576") long maxAnswerBytes) {

    public Gateway {
      atLeastOne("max-request-bytes", maxRequestBytes);
      atLeastOne("max-answer-bytes", maxAnswerBytes);
    }

    // Below one byte a gateway would refuse every request or cut every answer, as the controller
    // refuses such a setting too.
    private static void atLeastOne(String key, long value) {
      if (value < 1) {
        throw new IllegalArgumentException(
            "aisolate.gateway." + key + " must be at least 1, not " + value);
      }
    }
  }

  /**
   * @param url the backend's ingest, whose port also answers the askers' audit keys, so the pod
   *     seals every line unless {@code text} is {@code clear}; blank: none (a headless install),
   *     the lines go to stdout alone, in clear
   * @param tokenFile the version's ingest token, mounted from its Secret
   * @param bufferDir unsent lines, on the pod's emptyDir
   * @param bufferMax the buffer's bound; a plain number is bytes, as the controller renders a
   *     gateway's
   * @param failClosed when the buffer is full or the asker's key cannot be had, the pod refuses new
   *     questions; off, it answers them and drops their lines
   * @param stdout each line printed to stdout too, for a SIEM
   * @param text the install's {@code platform.audit.text} as the controller wrote it, read once at
   *     start through {@link com.reportix.aisolate.config.AuditText#of}: {@code sealed} (blank and
   *     none included) or {@code clear}, a development install's, whose pods with an ingest write
   *     their lines in clear
   */
  public record Audit(
      String url,
      String tokenFile,
      @DefaultValue("/var/lib/aisolate/audit") String bufferDir,
      @DefaultValue("64MB") DataSize bufferMax,
      @DefaultValue("true") boolean failClosed,
      @DefaultValue("true") boolean stdout,
      String text) {}

  /**
   * @param url the backend's conversation endpoints, {@code …/v1/conversations}, called with the
   *     audit's ingest token; blank: none, the pod's own memory
   */
  public record Conversations(String url) {}

  public record Config(String dir, String revision, String discoveryDir) {

    /** A discovery pod's: the discovery mount and no documents, so no version to serve. */
    public boolean discoveryOnly() {
      return discoveryDir != null && !discoveryDir.isBlank() && (dir == null || dir.isBlank());
    }
  }

  public record ToolServer(@DefaultValue("http://localhost:8081/mcp") String url) {}

  /**
   * @param callsPerMinute the calls a person may make through the door and the lending entry
   *     together in any 60 seconds, the install's {@code platform.tools.callsPerMinute}
   * @param pods how many airlock pods of the version share that figure, the Deployment's replicas:
   *     each pod admits its share alone, as pods keep no state with one another
   */
  public record Tools(@DefaultValue("30") int callsPerMinute, @DefaultValue("1") int pods) {}

  /**
   * What one exchange may cost. {@code maxDuration} is a backstop checked between steps: the
   * per-call HTTP timeouts are what actually bound an exchange, and they are sized to fit inside
   * it.
   */
  public record Exchange(@DefaultValue("8m") Duration maxDuration) {}
}
