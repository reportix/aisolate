package com.reportix.aisolate.backend.domain.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.domain.conversation.ConversationTicket.Claims;
import com.reportix.aisolate.config.AuditIngestToken;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.stream.Stream;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;

/**
 * The ticket an open hands a pod and an append names its person with: what it carries comes back
 * whole, and a ticket altered, expired, of another key, of no key, or of another shape is refused
 * alike, saying nothing of itself.
 */
class ConversationTicketTest {

  private static final String KEY = "test-ingest-key";

  /** Of the first release, computed outside this code base under {@link #KEY}. */
  private static final String VECTOR =
      "eyJpZCI6IjAwMDEwMjAzMDQwNTA2MDcwODA5MGEwYjBjMGQwZTBmIiwic3BhY2UiOiJoci1zcGFjZSIsImFpcmxvY2siOiJoci1jb250"
          + "cmFjdHMiLCJ2ZXJzaW9uIjoidjEiLCJzdWIiOiJmM2IwYzQ0Mi05OGZjLTRjMWMtOGI3OS0xZDZmMmE1ZTljMTAiLCJjb252ZXJz"
          + "YXRpb24iOiI5ZjFjMmE3ZS02YjBkLTRjOGUtYTFmMy01ZDJlOGI3YzRhMTAiLCJleHAiOjE3OTYyOTIwMDB9"
          + ".bzi5wH2nu-bbb6nWqr7GkKUq2uuOSHn3dQRiIFHwrqw";

  private static final String VECTOR_PAYLOAD = VECTOR.substring(0, VECTOR.indexOf('.'));
  private static final String VECTOR_SIGNATURE = VECTOR.substring(VECTOR.indexOf('.') + 1);
  private static final String VECTOR_ID = "000102030405060708090a0b0c0d0e0f";

  /**
   * The vector's payload as its issuer wrote it, taken from the vector so that a ticket issued here
   * is held to the vector and not to a copy: {@code
   * {"id":"000102030405060708090a0b0c0d0e0f","space":"hr-space","airlock":"hr-contracts",
   * "version":"v1","sub":"f3b0c442-98fc-4c1c-8b79-1d6f2a5e9c10",
   * "conversation":"9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10","exp":1796292000}}, on one line.
   */
  private static final String VECTOR_JSON =
      new String(Base64.getUrlDecoder().decode(VECTOR_PAYLOAD), StandardCharsets.UTF_8);

  private static final String SUBJECT = "f3b0c442-98fc-4c1c-8b79-1d6f2a5e9c10";
  private static final String CONVERSATION = "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10";

  /** Thirty minutes before the vector's expiry, so a ticket issued now expires with it. */
  private static final Clock ISSUED = clockAt("2026-12-03T09:30:00Z");

  /** One second before the vector's expiry. */
  private static final Clock BEFORE = clockAt("2026-12-03T09:59:59Z");

  private static final String LABEL = "aisolate-conversation-ticket/v1";

  @Test
  void givenATicketOfTheFirstRelease_whenVerified_thenItsClaims() {
    // Arrange: computed outside this code base, under the ingest key "test-ingest-key"
    String ticket =
        "eyJpZCI6IjAwMDEwMjAzMDQwNTA2MDcwODA5MGEwYjBjMGQwZTBmIiwic3BhY2UiOiJoci1zcGFjZSIsImFpcmxvY2siOiJoci1jb250"
            + "cmFjdHMiLCJ2ZXJzaW9uIjoidjEiLCJzdWIiOiJmM2IwYzQ0Mi05OGZjLTRjMWMtOGI3OS0xZDZmMmE1ZTljMTAiLCJjb252ZXJz"
            + "YXRpb24iOiI5ZjFjMmE3ZS02YjBkLTRjOGUtYTFmMy01ZDJlOGI3YzRhMTAiLCJleHAiOjE3OTYyOTIwMDB9"
            + ".bzi5wH2nu-bbb6nWqr7GkKUq2uuOSHn3dQRiIFHwrqw";
    Clock before = Clock.fixed(Instant.parse("2026-12-03T09:59:59Z"), ZoneOffset.UTC);

    // Act
    Claims claims = new ConversationTicket("test-ingest-key", before).verify(ticket);

    // Assert
    assertThat(claims)
        .isEqualTo(
            new Claims(
                "000102030405060708090a0b0c0d0e0f",
                "hr-space",
                "hr-contracts",
                "v1",
                "f3b0c442-98fc-4c1c-8b79-1d6f2a5e9c10",
                "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10",
                Instant.parse("2026-12-03T10:00:00Z")));
  }

  /**
   * The id is random, so no ticket issued here is the vector; with the vector's names, issued 30
   * minutes before its expiry, it is the vector but for the id: the keys and their order, compact
   * JSON, base64url without padding, and the signature under the key derived from the ingest key.
   */
  @Test
  void givenTheNamesOfTheFirstRelease_whenIssued_thenItsTicketButForTheId() {
    // Arrange
    ConversationTicket tickets = new ConversationTicket(KEY, ISSUED);

    // Act
    String ticket = tickets.issue("hr-space", "hr-contracts", "v1", SUBJECT, CONVERSATION);

    // Assert
    String payload = base64url(VECTOR_JSON.replace(VECTOR_ID, tickets.verify(ticket).id()));
    assertThat(ticket).isEqualTo(payload + "." + base64url(hmac(signingKey(KEY), payload)));
  }

  @Test
  void givenATicket_whenVerified_thenWhatWasIssued() {
    // Arrange
    ConversationTicket tickets = new ConversationTicket(KEY, ISSUED);
    String first = tickets.issue("hr-space", "hr-contracts", "v1", SUBJECT, CONVERSATION);
    String second = tickets.issue("hr-space", "hr-contracts", "v1", SUBJECT, CONVERSATION);

    // Act
    Claims claims = tickets.verify(first);
    Claims secondClaims = tickets.verify(second);

    // Assert
    assertThat(claims)
        .isEqualTo(
            new Claims(
                claims.id(),
                "hr-space",
                "hr-contracts",
                "v1",
                SUBJECT,
                CONVERSATION,
                Instant.parse("2026-12-03T10:00:00Z")));
    assertThat(claims.id()).matches("[0-9a-f]{32}");
    assertThat(secondClaims.id()).isNotEqualTo(claims.id());
  }

  @Test
  void givenATicketAtItsExpiry_whenVerified_thenRefused() {
    // Arrange
    ConversationTicket oneSecondBefore = new ConversationTicket(KEY, BEFORE);
    ConversationTicket atExpiry = new ConversationTicket(KEY, clockAt("2026-12-03T10:00:00Z"));
    ConversationTicket after = new ConversationTicket(KEY, clockAt("2026-12-03T10:00:01Z"));

    // Act
    Claims valid = oneSecondBefore.verify(VECTOR);
    Throwable atIt = catchThrowable(() -> atExpiry.verify(VECTOR));
    Throwable afterIt = catchThrowable(() -> after.verify(VECTOR));

    // Assert
    assertThat(valid.expires()).isEqualTo(Instant.parse("2026-12-03T10:00:00Z"));
    assertRefused(atIt);
    assertRefused(afterIt);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("alteredTickets")
  void givenAnAlteredTicket_whenVerified_thenRefused(String altered) {
    // Arrange
    ConversationTicket tickets = new ConversationTicket(KEY, BEFORE);

    // Act
    Throwable refusal = catchThrowable(() -> tickets.verify(altered));

    // Assert
    assertRefused(refusal);
  }

  static Stream<Arguments> alteredTickets() {
    String another =
        new ConversationTicket(KEY, ISSUED)
            .issue("hr-space", "hr-contracts", "v1", "someone-else", CONVERSATION);
    return Stream.of(
        arguments(
            named(
                "one character of the payload: its expiry ten seconds later",
                // "MDB9" is the base64 of the expiry's last digits "00}", "MTB9" of "10}"
                VECTOR_PAYLOAD.replace("MDB9", "MTB9") + "." + VECTOR_SIGNATURE)),
        arguments(
            named(
                "one character of the signature",
                VECTOR_PAYLOAD + ".c" + VECTOR_SIGNATURE.substring(1))),
        arguments(
            named(
                // 256 bits in 43 characters leave the last one's two low bits unused: 'x' decodes
                // as 'w' does, so a ticket compared by its decoded signature would pass
                "the signature's last character, in the bits base64 leaves unused",
                VECTOR.substring(0, VECTOR.length() - 1) + "x")),
        arguments(named("the signature padded", VECTOR + "=")),
        arguments(
            named(
                "another ticket's payload under this signature",
                another.substring(0, another.indexOf('.')) + "." + VECTOR_SIGNATURE)),
        arguments(
            named(
                "the payload re-encoded with another sub",
                base64url(VECTOR_JSON.replace(SUBJECT, "someone-else")) + "." + VECTOR_SIGNATURE)));
  }

  @Test
  void givenATicketUnderAnotherIngestKey_whenVerified_thenRefused() {
    // Arrange
    String ticket =
        new ConversationTicket("another-ingest-key", ISSUED)
            .issue("hr-space", "hr-contracts", "v1", SUBJECT, CONVERSATION);

    // Act
    Throwable refusal = catchThrowable(() -> new ConversationTicket(KEY, BEFORE).verify(ticket));

    // Assert
    assertRefused(refusal);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("noTickets")
  void givenNoTicket_whenVerified_thenRefused(String ticket) {
    // Arrange
    ConversationTicket tickets = new ConversationTicket(KEY, BEFORE);

    // Act
    Throwable refusal = catchThrowable(() -> tickets.verify(ticket));

    // Assert
    assertRefused(refusal);
  }

  static Stream<Arguments> noTickets() {
    return Stream.of(
        arguments((Object) null),
        arguments(""),
        arguments("."),
        arguments("a"),
        arguments("a.b.c"),
        arguments("é.é"),
        arguments(named("5,000 letters", "a".repeat(5_000))));
  }

  /**
   * Only a payload under the ticket's key reaches the parser, so these are signed here, as a ticket
   * is: whatever the key signed, a payload that is not the contract's is refused, and nothing else
   * escapes.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("otherPayloads")
  void givenAPayloadOfAnotherShapeUnderTheKey_whenVerified_thenRefused(String payload) {
    // Arrange
    ConversationTicket tickets = new ConversationTicket(KEY, BEFORE);
    String ticket = payload + "." + base64url(hmac(signingKey(KEY), payload));

    // Act
    Throwable refusal = catchThrowable(() -> tickets.verify(ticket));

    // Assert
    assertRefused(refusal);
  }

  static Stream<Arguments> otherPayloads() {
    String exp = "\"exp\":1796292000";
    return Stream.of(
        arguments(named("no base64", "a")),
        arguments(named("no JSON", base64url("not json"))),
        arguments(named("nothing but a space", base64url(" "))),
        arguments(named("an array", base64url("[" + VECTOR_JSON + "]"))),
        arguments(named("JSON and more", base64url(VECTOR_JSON + "{}"))),
        arguments(
            named("a key missing", base64url(VECTOR_JSON.replace(",\"version\":\"v1\"", "")))),
        arguments(named("a key more", base64url(VECTOR_JSON.replace(exp, exp + ",\"more\":1")))),
        arguments(
            named(
                "a sub that is a number",
                base64url(VECTOR_JSON.replace("\"" + SUBJECT + "\"", "42")))),
        arguments(
            named(
                "a sub that is null",
                base64url(VECTOR_JSON.replace("\"" + SUBJECT + "\"", "null")))),
        arguments(
            named(
                "an exp that is text",
                base64url(VECTOR_JSON.replace(exp, "\"exp\":\"1796292000\"")))),
        arguments(named("an exp with a fraction", base64url(VECTOR_JSON.replace(exp, exp + ".5")))),
        arguments(
            named(
                "an exp past any long",
                base64url(VECTOR_JSON.replace(exp, "\"exp\":1" + "0".repeat(20))))),
        arguments(
            named(
                "an exp past any instant",
                base64url(VECTOR_JSON.replace(exp, "\"exp\":" + Long.MAX_VALUE)))));
  }

  /**
   * A pod holds its version's ingest token, and the developer's code shares the pod: neither the
   * token, nor a ticket signed with it, nor one signed with the ingest key the token is derived
   * from is a ticket.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("ingestTokens")
  void givenAnIngestToken_whenVerifiedAsATicket_thenRefused(String presented) {
    // Arrange
    ConversationTicket tickets = new ConversationTicket(KEY, BEFORE);

    // Act
    Throwable refusal = catchThrowable(() -> tickets.verify(presented));

    // Assert
    assertRefused(refusal);
  }

  static Stream<Arguments> ingestTokens() {
    String token = AuditIngestToken.of(KEY, "hr-space", "hr-contracts", "v1");
    return Stream.of(
        arguments(named("the version's ingest token", token)),
        arguments(
            named(
                "the payload signed with the ingest key itself",
                VECTOR_PAYLOAD + "." + base64url(hmac(bytes(KEY), VECTOR_PAYLOAD)))),
        arguments(
            named(
                "the payload signed with the version's ingest token",
                VECTOR_PAYLOAD + "." + base64url(hmac(bytes(token), VECTOR_PAYLOAD)))));
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = " ")
  void givenNoIngestKey_whenIssued_thenNoTicket(String ingestKey) {
    // Arrange
    ConversationTicket tickets = new ConversationTicket(ingestKey, ISSUED);

    // Act
    Throwable failure =
        catchThrowable(
            () -> tickets.issue("hr-space", "hr-contracts", "v1", SUBJECT, CONVERSATION));

    // Assert
    assertThat(failure).isInstanceOf(IllegalStateException.class);
  }

  /** The ticket is signed as one would be under the blank key: no ingest token matches either. */
  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = " ")
  void givenNoIngestKey_whenVerified_thenRefused(String ingestKey) {
    // Arrange
    ConversationTicket tickets = new ConversationTicket(ingestKey, BEFORE);
    String ticket = VECTOR_PAYLOAD + "." + base64url(hmac(signingKey(" "), VECTOR_PAYLOAD));

    // Act
    Throwable refusal = catchThrowable(() -> tickets.verify(ticket));

    // Assert
    assertRefused(refusal);
  }

  /**
   * Written, a null would be JSON's null, which {@code verify} refuses: a ticket no append could
   * use. Refused at the issue, it is the caller's fault where it is made.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("namesWithANull")
  void givenANullName_whenIssued_thenNoTicket(
      String space, String airlock, String version, String subject, String conversation) {
    // Arrange
    ConversationTicket tickets = new ConversationTicket(KEY, ISSUED);

    // Act
    Throwable failure =
        catchThrowable(() -> tickets.issue(space, airlock, version, subject, conversation));

    // Assert
    assertThat(failure).isInstanceOf(NullPointerException.class);
  }

  static Stream<Arguments> namesWithANull() {
    return Stream.of(
        arguments(named("no space", null), "hr-contracts", "v1", SUBJECT, CONVERSATION),
        arguments(named("no airlock", "hr-space"), null, "v1", SUBJECT, CONVERSATION),
        arguments(named("no version", "hr-space"), "hr-contracts", null, SUBJECT, CONVERSATION),
        arguments(named("no subject", "hr-space"), "hr-contracts", "v1", null, CONVERSATION),
        arguments(named("no conversation", "hr-space"), "hr-contracts", "v1", SUBJECT, null));
  }

  /**
   * The append's body may hold a megabyte, and a ticket is read before anything is checked: one
   * longer than any the open issues is refused before its HMAC, even signed.
   */
  @Test
  void givenATicketOfMoreThan4096Characters_whenVerified_thenRefusedThoughSigned() {
    // Arrange: issued here, so signed; the longest of at most 4,096 characters, and the next
    ConversationTicket tickets = new ConversationTicket(KEY, ISSUED);
    String longest = null;
    String longer = null;
    for (int length = 2_700; longer == null; length++) {
      String ticket =
          tickets.issue("s".repeat(length), "hr-contracts", "v1", SUBJECT, CONVERSATION);
      if (ticket.length() <= 4_096) {
        longest = ticket;
      } else {
        longer = ticket;
      }
    }
    String ofTheLongest = longest;
    String ofTheLonger = longer;

    // Act
    Throwable kept = catchThrowable(() -> tickets.verify(ofTheLongest));
    Throwable refusal = catchThrowable(() -> tickets.verify(ofTheLonger));

    // Assert
    assertThat(longest).as("the first ticket issued is already longer").isNotNull();
    assertThat(kept).isNull();
    assertRefused(refusal);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("awkwardSubjects")
  void givenAnAwkwardSubject_whenIssued_thenItComesBackWhole(String subject) {
    // Arrange
    ConversationTicket tickets = new ConversationTicket(KEY, ISSUED);
    String ticket = tickets.issue("hr-space", "hr-contracts", "v1", subject, CONVERSATION);

    // Act
    Claims claims = tickets.verify(ticket);

    // Assert
    assertThat(claims.subject()).isEqualTo(subject);
  }

  static Stream<Arguments> awkwardSubjects() {
    return Stream.of(
        arguments(named("a bar", "auth0|abc")),
        arguments(named("a dot", "a.b")),
        arguments(named("letters past ASCII", "jürgen@例え.example")),
        arguments(named("quotes and a backslash", "say \"hi\" \\ bye")),
        arguments(named("1,024 bytes", "é".repeat(512))),
        // no UTF-8 can carry it: a payload written as text and then encoded would bring back a '?',
        // which may be another person's subject
        arguments(named("a lone surrogate", "a\uD800b")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("refusedTickets")
  void givenARefusedTicket_whenRefused_thenTheMessageHoldsNoTicket(String ticket, Clock clock) {
    // Arrange
    ConversationTicket tickets = new ConversationTicket(KEY, clock);

    // Act
    Throwable refusal = catchThrowable(() -> tickets.verify(ticket));

    // Assert
    assertRefused(refusal);
    assertThat(refusal).hasNoCause();
    assertThat(refusal.getSuppressed()).isEmpty();
    assertThat(refusal.toString()).doesNotContain(VECTOR_PAYLOAD).doesNotContain(VECTOR_SIGNATURE);
  }

  static Stream<Arguments> refusedTickets() {
    return Stream.of(
        arguments(named("expired", VECTOR), clockAt("2026-12-03T10:00:00Z")),
        arguments(named("altered", VECTOR.substring(0, VECTOR.length() - 2) + "AA"), BEFORE),
        arguments(named("of another shape", VECTOR + "." + VECTOR_SIGNATURE), BEFORE),
        arguments(
            named(
                "under another key",
                VECTOR_PAYLOAD + "." + base64url(hmac(signingKey("k"), VECTOR_PAYLOAD))),
            BEFORE));
  }

  /** A record would print them, and no log line carries a conversation id, nor the person. */
  @Test
  void givenClaims_whenPrinted_thenNeitherThePersonNorTheConversation() {
    // Arrange
    Claims claims = new ConversationTicket(KEY, BEFORE).verify(VECTOR);

    // Act
    String printed = claims.toString();

    // Assert
    assertThat(printed).contains(VECTOR_ID).doesNotContain(SUBJECT).doesNotContain(CONVERSATION);
  }

  private static void assertRefused(Throwable refusal) {
    assertThat(refusal).isInstanceOf(ConversationException.class).hasMessage("ticket refused");
    assertThat(((ConversationException) refusal).getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
  }

  private static Clock clockAt(String instant) {
    return Clock.fixed(Instant.parse(instant), ZoneOffset.UTC);
  }

  /** The ticket's key, derived here as the contract says, apart from the class under test. */
  private static byte[] signingKey(String ingestKey) {
    return hmac(bytes(ingestKey), LABEL);
  }

  private static byte[] hmac(byte[] key, String message) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(key, "HmacSHA256"));
      return mac.doFinal(bytes(message));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String base64url(byte[] bytes) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  private static String base64url(String text) {
    return base64url(bytes(text));
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }
}
