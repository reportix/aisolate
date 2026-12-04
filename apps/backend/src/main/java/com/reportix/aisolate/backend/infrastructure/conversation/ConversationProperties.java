package com.reportix.aisolate.backend.infrastructure.conversation;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The install's bounds on what its airlocks keep of conversations ({@code
 * aisolate.conversations.*}). A value below 1 stops the backend at start: whether conversations are
 * kept is each airlock's to say, and a bound of 0 would keep none for all of them while their
 * settings say they do. So does a largest answer above {@link #MAX_ANSWER_BYTES_CAP}.
 *
 * @param retentionDays idle days before a conversation is removed, for an airlock that names none
 * @param maxRetentionDays the cap on any airlock's days, and on the install's own
 * @param maxExchanges the exchanges a conversation keeps: an append beyond them removes the oldest
 * @param maxPerPerson the conversations a person keeps in one airlock: a new one beyond them
 *     removes the one idle the longest
 * @param maxAnswerBytes the largest answer document kept, in bytes of UTF-8: a larger one is not
 *     kept, and its question is
 */
@ConfigurationProperties("aisolate.conversations")
public record ConversationProperties(
    @DefaultValue("30") int retentionDays,
    @DefaultValue("90") int maxRetentionDays,
    @DefaultValue("200") int maxExchanges,
    @DefaultValue("500") int maxPerPerson,
    @DefaultValue("262144") int maxAnswerBytes) {

  /**
   * 16 MiB: an append reads twice the largest answer beyond its 1 MiB, and above this one request
   * could hold tens of megabytes.
   */
  public static final int MAX_ANSWER_BYTES_CAP = 16 * 1024 * 1024;

  public ConversationProperties {
    requireAtLeastOne("AISOLATE_CONVERSATIONS_RETENTION_DAYS", retentionDays);
    requireAtLeastOne("AISOLATE_CONVERSATIONS_MAX_RETENTION_DAYS", maxRetentionDays);
    requireAtLeastOne("AISOLATE_CONVERSATIONS_MAX_EXCHANGES", maxExchanges);
    requireAtLeastOne("AISOLATE_CONVERSATIONS_MAX_PER_PERSON", maxPerPerson);
    requireAtLeastOne("AISOLATE_CONVERSATIONS_MAX_ANSWER_BYTES", maxAnswerBytes);
    if (maxAnswerBytes > MAX_ANSWER_BYTES_CAP) {
      throw new IllegalStateException(
          "AISOLATE_CONVERSATIONS_MAX_ANSWER_BYTES must be at most "
              + MAX_ANSWER_BYTES_CAP
              + ": it is "
              + maxAnswerBytes);
    }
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
