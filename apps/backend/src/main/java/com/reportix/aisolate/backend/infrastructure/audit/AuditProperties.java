package com.reportix.aisolate.backend.infrastructure.audit;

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
 */
@ConfigurationProperties("aisolate.audit")
public record AuditProperties(
    String ingestKey,
    @DefaultValue("8085") int ingestPort,
    @DefaultValue("84") int retentionMonths,
    String entity) {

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
