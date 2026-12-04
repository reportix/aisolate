package com.reportix.aisolate.backend.infrastructure.audit;

import com.reportix.aisolate.config.AuditText;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The audit trail's settings ({@code aisolate.audit.*}).
 *
 * @param ingestKey the install's key every airlock's ingest token is derived from, shared with the
 *     controller only; blank: no line is admitted
 * @param ingestPort the port the airlock pods hand their lines over on, apart from the API's
 * @param retentionMonths whole months kept before the current one; older months are dropped
 * @param entity the organisation the export's XBRL report is of: an LEI or {@code <scheme>:<id>}
 * @param text whether the install's pods seal their lines' text, as {@link AuditText#of} reads it:
 *     {@code sealed} (blank included) or {@code clear}, a development install's
 */
@ConfigurationProperties("aisolate.audit")
public record AuditProperties(
    String ingestKey,
    @DefaultValue("8085") int ingestPort,
    @DefaultValue("84") int retentionMonths,
    String entity,
    @DefaultValue("") String text) {

  /**
   * Read here, as the settings are bound with the context, so a value that is neither mode stops
   * the backend at start rather than at the first line, which it would refuse or take wrongly.
   *
   * @throws IllegalArgumentException with {@link AuditText#of}'s sentence
   */
  public AuditProperties {
    AuditText.of(text);
  }

  /** Whether the install seals its lines' text: what its ingest takes. */
  public AuditText textMode() {
    return AuditText.of(text);
  }

  /**
   * A gateway's limits ({@code aisolate.gateway.*}), the values the controller gives the gateway
   * pods: a gateway's line holds a whole request or answer sealed, so the largest line the trail
   * takes follows them.
   *
   * @param maxRequestBytes the largest request body a gateway takes, in bytes
   * @param maxAnswerBytes the largest answer a gateway delivers, in bytes of its line's answer part
   */
  @ConfigurationProperties("aisolate.gateway")
  public record Gateway(
      @DefaultValue("1048576") long maxRequestBytes,
      @DefaultValue("1048576") long maxAnswerBytes) {}
}
