package com.reportix.aisolate.backend.domain.conversation;

import com.reportix.aisolate.backend.infrastructure.audit.AuditProperties;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Objects;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The ticket the open hands a pod, which its append comes back with minutes later, without the
 * person's token: it names the version, the person and the conversation the open checked, for
 * {@link #LIFE}. {@code <base64url of its JSON>.<base64url of the HMAC-SHA256 of that text>},
 * without padding, under a key derived from the install's ingest key; the pod never reads it.
 *
 * <p>Every refusal is the same 403 {@code ticket refused}, which holds nothing of the ticket.
 */
@Component
public class ConversationTicket {

  public static final Duration LIFE = Duration.ofMinutes(30);

  /**
   * The longest ticket read: the append's body may hold a megabyte, and its ticket is read before
   * anything else of it is checked. One the open issues, of the longest names, is under 3,200
   * characters for a subject of 1,024 bytes, quotes included, which JSON doubles; only a subject of
   * some 450 control characters, which it writes in six each, would make one longer.
   */
  static final int MAX_LENGTH = 4_096;

  /**
   * One slash: an ingest token is the HMAC of a name with two under the same ingest key, a code
   * token of one with three, so the key derived with it is never a token a pod holds.
   */
  private static final String LABEL = "aisolate-conversation-ticket/v1";

  private static final String HMAC = "HmacSHA256";
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final Base64.Encoder BASE64URL = Base64.getUrlEncoder().withoutPadding();

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** How many keys the payload has: id, space, airlock, version, sub, conversation, exp. */
  private static final int KEYS = 7;

  /** What a ticket says: the version, the person ({@code sub}) and the conversation. */
  public record Claims(
      String id,
      String space,
      String airlock,
      String version,
      String subject,
      String conversation,
      Instant expires) {

    /** Neither the person nor the conversation, which no log line carries: a record prints both. */
    @Override
    public String toString() {
      return "Claims[id="
          + id
          + ", version="
          + space
          + "/"
          + airlock
          + "/"
          + version
          + ", expires="
          + expires
          + "]";
    }
  }

  /** Null without an ingest key: then no ticket is issued, and none verifies. */
  private final SecretKeySpec signingKey;

  private final Clock clock;

  @Autowired
  public ConversationTicket(AuditProperties audit) {
    this(audit.ingestKey(), Clock.systemUTC());
  }

  ConversationTicket(String ingestKey, Clock clock) {
    this.signingKey = ingestKey == null || ingestKey.isBlank() ? null : derived(ingestKey);
    this.clock = clock;
  }

  /**
   * A ticket for the person's conversation with the version, which expires {@link #LIFE} from now.
   *
   * @param conversation the id the request named, {@code default} when it named none
   * @throws IllegalStateException without an ingest key
   * @throws NullPointerException for a name missing: written as JSON's null, it would make a ticket
   *     {@link #verify} refuses
   */
  public String issue(
      String space, String airlock, String version, String subject, String conversation) {
    Objects.requireNonNull(space, "space");
    Objects.requireNonNull(airlock, "airlock");
    Objects.requireNonNull(version, "version");
    Objects.requireNonNull(subject, "subject");
    Objects.requireNonNull(conversation, "conversation");
    if (signingKey == null) {
      throw new IllegalStateException("no ingest key: no ticket is issued");
    }
    byte[] id = new byte[16];
    RANDOM.nextBytes(id);
    // the keys in the contract's order, which an object node keeps
    ObjectNode payload = JSON.createObjectNode();
    payload.put("id", HexFormat.of().formatHex(id));
    payload.put("space", space);
    payload.put("airlock", airlock);
    payload.put("version", version);
    payload.put("sub", subject);
    payload.put("conversation", conversation);
    // whole seconds, cut down: a ticket never outlives LIFE
    payload.put("exp", clock.instant().plus(LIFE).getEpochSecond());
    String encoded = BASE64URL.encodeToString(JSON.writeValueAsBytes(payload));
    return encoded + "." + signature(encoded);
  }

  /**
   * What a ticket this install issued says, until it expires.
   *
   * @throws ConversationException 403 "ticket refused": malformed, altered, under another key, or
   *     expired
   */
  public Claims verify(String ticket) {
    if (signingKey == null || !wellFormed(ticket)) {
      throw refused();
    }
    int dot = ticket.indexOf('.');
    String payload = ticket.substring(0, dot);
    // The texts compared, not the bytes they decode to: a decoder ignores the bits base64 leaves
    // unused in the last character, and takes padding, so one signature would have several texts.
    if (!MessageDigest.isEqual(
        signature(payload).getBytes(StandardCharsets.US_ASCII),
        ticket.substring(dot + 1).getBytes(StandardCharsets.US_ASCII))) {
      throw refused();
    }
    Claims claims = claims(payload);
    if (!clock.instant().isBefore(claims.expires())) {
      throw refused();
    }
    return claims;
  }

  /**
   * Two runs of base64url's alphabet around one dot, so that what follows is ASCII, and no longer
   * than {@link #MAX_LENGTH}: judged before any HMAC is computed.
   */
  private static boolean wellFormed(String ticket) {
    if (ticket == null || ticket.length() > MAX_LENGTH) {
      return false;
    }
    int dot = ticket.indexOf('.');
    if (dot < 1 || dot == ticket.length() - 1 || ticket.indexOf('.', dot + 1) >= 0) {
      return false;
    }
    for (int i = 0; i < ticket.length(); i++) {
      char c = ticket.charAt(i);
      boolean base64url =
          (c >= 'A' && c <= 'Z')
              || (c >= 'a' && c <= 'z')
              || (c >= '0' && c <= '9')
              || c == '-'
              || c == '_';
      if (!base64url && i != dot) {
        return false;
      }
    }
    return true;
  }

  /**
   * Of a payload whose signature held, so one this class wrote; held to the contract all the same,
   * since a refusal is the one answer for anything else.
   */
  private static Claims claims(String payload) {
    try {
      JsonNode json = JSON.readTree(Base64.getUrlDecoder().decode(payload));
      JsonNode exp = json.path("exp");
      if (!json.isObject()
          || json.size() != KEYS
          || !exp.isIntegralNumber()
          || !exp.canConvertToLong()) {
        throw refused();
      }
      return new Claims(
          string(json, "id"),
          string(json, "space"),
          string(json, "airlock"),
          string(json, "version"),
          string(json, "sub"),
          string(json, "conversation"),
          Instant.ofEpochSecond(exp.longValue()));
    } catch (IllegalArgumentException | JacksonException | DateTimeException malformed) {
      // never the cause: a parser's message quotes what it read
      throw refused();
    }
  }

  private static String string(JsonNode json, String key) {
    JsonNode value = json.path(key);
    if (!value.isString()) {
      throw refused();
    }
    return value.stringValue();
  }

  /** The same for every refusal, and nothing of the ticket in it. */
  private static ConversationException refused() {
    return new ConversationException(HttpStatus.FORBIDDEN, "ticket refused");
  }

  private String signature(String payload) {
    return BASE64URL.encodeToString(hmac(signingKey, payload.getBytes(StandardCharsets.US_ASCII)));
  }

  private static SecretKeySpec derived(String ingestKey) {
    byte[] ingest = ingestKey.getBytes(StandardCharsets.UTF_8);
    byte[] key = hmac(new SecretKeySpec(ingest, HMAC), LABEL.getBytes(StandardCharsets.UTF_8));
    try {
      return new SecretKeySpec(key, HMAC);
    } finally {
      // each key spec holds a copy of its own
      Arrays.fill(ingest, (byte) 0);
      Arrays.fill(key, (byte) 0);
    }
  }

  private static byte[] hmac(Key key, byte[] message) {
    try {
      Mac mac = Mac.getInstance(HMAC);
      mac.init(key);
      return mac.doFinal(message);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
