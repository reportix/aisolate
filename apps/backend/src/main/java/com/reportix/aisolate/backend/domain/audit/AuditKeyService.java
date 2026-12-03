package com.reportix.aisolate.backend.domain.audit;

import com.reportix.aisolate.backend.domain.personkey.PersonKey;
import com.reportix.aisolate.backend.domain.personkey.PersonKeyDirectory;
import com.reportix.aisolate.backend.infrastructure.audit.AuditProperties;
import com.reportix.aisolate.backend.infrastructure.keys.KeyPurpose;
import com.reportix.aisolate.backend.infrastructure.keys.KeyServiceUnavailableException;
import com.reportix.aisolate.backend.infrastructure.keys.KeySubject;
import com.reportix.aisolate.config.AuditIngestToken;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A person's audit key for the airlock pod that seals their lines: the public half, made the first
 * time a pod asks for it. A pod asks with the ingest token of its version, as it hands its lines
 * over, and an airlock has only so many new keys made in a minute: its own code names the subject,
 * and could name persons that do not exist.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AuditKeyService {

  /** A request is four names: the longest subject a key is made for is a quarter of this. */
  static final int MAX_REQUEST = 4 * 1024;

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final PersonKeyDirectory directory;
  private final AuditProperties properties;
  private final NewKeyLimiter limiter;

  /**
   * @param publicKey DER SubjectPublicKeyInfo
   */
  public record Issued(String keyId, byte[] publicKey) {}

  /** What a pod asks: the version it is, and the person. */
  private record Request(String space, String airlock, String version, String subject) {}

  /**
   * The person's key, made if they have none. In no transaction: {@link
   * PersonKeyDirectory#getOrCreate} refuses one.
   *
   * @param token the bearer the pod sent; null without one
   * @param json the request's body; null without one
   * @throws AuditException in this order: 401 without a token; 400 for a body that is no request;
   *     403 for a token that is not the ingest token of the version the request names, which it is
   *     of no name with a slash ({@link AuditIngestToken#matches}); 400 for a subject no key can be
   *     for; 429 when the person has no key and the airlock made its new keys of this minute; 503
   *     when the key service cannot make one now
   */
  public Issued keyFor(String token, String json) {
    if (token == null || token.isBlank()) {
      throw new AuditException(HttpStatus.UNAUTHORIZED, "an ingest token is required");
    }
    Request request = parse(json);
    // before the subject is judged and before anything is looked up: a caller the token does not
    // admit learns nothing but that
    if (!AuditIngestToken.matches(
        properties.ingestKey(), token, request.space(), request.airlock(), request.version())) {
      throw new AuditException(HttpStatus.FORBIDDEN, "forbidden");
    }
    try {
      KeySubject.require(request.subject());
    } catch (IllegalArgumentException e) {
      // the one judgment's own sentence, which says what is wrong and never the subject
      throw AuditException.invalid(e.getMessage());
    }
    // a person who has a key is served whatever the limit and the key service say
    Optional<PersonKey> stored = directory.find(request.subject(), KeyPurpose.AUDIT_TEXT);
    if (stored.isPresent()) {
      warnIfNotCurrent(stored.get(), request);
      return issued(stored.get());
    }
    // the airlock's, over all its versions; the token check took no name with a slash, so the two
    // never read as another airlock's
    if (!limiter.tryAcquire(request.space() + "/" + request.airlock())) {
      throw new AuditException(
          HttpStatus.TOO_MANY_REQUESTS, "too many new keys for this airlock in the last minute");
    }
    try {
      return issued(directory.getOrCreate(request.subject(), KeyPurpose.AUDIT_TEXT));
    } catch (KeyServiceUnavailableException e) {
      // the reason is the operator's to read, not the pod's
      log.warn(
          "503 no audit key made for a person of {}/{}/{}: {}",
          request.space(),
          request.airlock(),
          request.version(),
          e.getMessage());
      throw new AuditException(
          HttpStatus.SERVICE_UNAVAILABLE, "the key service cannot make a key now");
    }
  }

  /**
   * At start, once the key service is there: how many persons have an audit key the present key
   * service and master key did not wrap, as a render that made a new master key leaves them. Their
   * lines are sealed under keys nothing here opens, and nothing else would say so. Counted in the
   * table, nothing unwrapped. Nothing is said when there is none, nor while the key service cannot
   * name its master key (a backend outside a cluster started without one), since it cannot tell.
   */
  @EventListener(ApplicationReadyEvent.class)
  public void reportKeysThePresentMasterKeyDoesNotOpen() {
    long notCurrent;
    try {
      notCurrent = directory.countNotCurrent(KeyPurpose.AUDIT_TEXT);
    } catch (KeyServiceUnavailableException unavailable) {
      return;
    }
    if (notCurrent > 0) {
      log.error(
          "persons whose audit key the present key service and master key did not wrap: {}; the"
              + " lines sealed for them cannot be opened with the present master key",
          notCurrent);
    }
  }

  /**
   * Served all the same: refusing it would lock the person out, and a second key for them is no
   * decision of this endpoint's. Said as often as it is asked for, which a pod does once an hour
   * per person, naming the key and never whose it is.
   */
  private void warnIfNotCurrent(PersonKey key, Request request) {
    boolean current;
    try {
      current = directory.isCurrent(key);
    } catch (KeyServiceUnavailableException unavailable) {
      // without its master key the key service cannot tell, and the key is served as before
      return;
    }
    if (!current) {
      log.warn(
          "audit key {} served to {}/{}/{} is not wrapped under the present master key: lines"
              + " sealed with it cannot be opened with the present master key",
          key.keyId(),
          request.space(),
          request.airlock(),
          request.version());
    }
  }

  private static Request parse(String json) {
    // in bytes, as a body is measured; no character takes less than one
    if (json != null
        && (json.length() > MAX_REQUEST
            || json.getBytes(StandardCharsets.UTF_8).length > MAX_REQUEST)) {
      throw AuditException.invalid("larger than 4 KiB");
    }
    JsonNode request;
    try {
      request = json == null ? null : JSON.readTree(json);
    } catch (JacksonException e) {
      // without its message, which quotes the body
      request = null;
    }
    if (request == null || !request.isObject()) {
      throw AuditException.invalid("not a JSON object");
    }
    return new Request(
        required(request, "space"),
        required(request, "airlock"),
        required(request, "version"),
        required(request, "subject"));
  }

  private static String required(JsonNode request, String field) {
    JsonNode value = request.path(field);
    if (!value.isString() || value.asString().isBlank()) {
      throw AuditException.invalid(field + ": required, a non-blank string");
    }
    return value.asString();
  }

  private static Issued issued(PersonKey key) {
    return new Issued(key.keyId(), key.publicKey());
  }
}
