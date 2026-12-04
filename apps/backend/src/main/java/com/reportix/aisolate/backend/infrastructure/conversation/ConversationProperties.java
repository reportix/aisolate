package com.reportix.aisolate.backend.infrastructure.conversation;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The install's bounds on what its airlocks keep of conversations ({@code
 * aisolate.conversations.*}). A value below 1 stops the backend at start: whether conversations are
 * kept is each airlock's to say, and a bound of 0 would keep none for all of them while their
 * settings say they do.
 *
 * @param retentionDays idle days before a conversation is removed, for an airlock that names none
 * @param maxRetentionDays the cap on any airlock's days, and on the install's own
 * @param maxExchanges the exchanges a conversation keeps: an append beyond them removes the oldest
 * @param maxPerPerson the conversations a person keeps in one airlock: a new one beyond them
 *     removes the one idle the longest
 */
@ConfigurationProperties("aisolate.conversations")
public record ConversationProperties(
    @DefaultValue("30") int retentionDays,
    @DefaultValue("90") int maxRetentionDays,
    @DefaultValue("200") int maxExchanges,
    @DefaultValue("500") int maxPerPerson) {

  public ConversationProperties {
    requireAtLeastOne("AISOLATE_CONVERSATIONS_RETENTION_DAYS", retentionDays);
    requireAtLeastOne("AISOLATE_CONVERSATIONS_MAX_RETENTION_DAYS", maxRetentionDays);
    requireAtLeastOne("AISOLATE_CONVERSATIONS_MAX_EXCHANGES", maxExchanges);
    requireAtLeastOne("AISOLATE_CONVERSATIONS_MAX_PER_PERSON", maxPerPerson);
  }

  /** The smaller of the airlock's days (the install's when null) and the cap. */
  public int retentionInForce(Integer airlockDays) {
    return Math.min(airlockDays == null ? retentionDays : airlockDays, maxRetentionDays);
  }

  private static void requireAtLeastOne(String variable, int value) {
    if (value < 1) {
      throw new IllegalStateException(variable + " must be at least 1: it is " + value);
    }
  }
}
