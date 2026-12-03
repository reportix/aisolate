package com.reportix.aisolate.airlock.domain.chat.audit;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The asker's audit key, which a pod with an ingest seals every line with: asked of the backend's
 * {@code POST /v1/audit/keys} on the ingest port, with the version's ingest token, and kept in
 * memory for an hour. One attempt per request, as the sink sends: a failure is neither retried nor
 * kept, so the next request asks again. A person is the token's {@code sub}; the pod serves one
 * airlock version, so the cache is keyed by the subject alone.
 */
public class AuditKeys {

  /** No ingest: enabled() is false. */
  public static final AuditKeys OFF = new AuditKeys(null, null, InstantSource.system());

  /** People whose key the pod keeps; the least recently used is forgotten beyond. */
  static final int MAX_ENTRIES = 10_000;

  /** How long a key is kept from when the backend answered it. */
  static final Duration KEPT = Duration.ofHours(1);

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /**
   * Standard base64 with its padding, as the backend writes {@code public_key}: neither the
   * URL-safe alphabet, nor a line break, nor a key without its padding is an answer of the
   * contract.
   */
  private static final Pattern PADDED_BASE64 =
      Pattern.compile("(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?");

  private final URI keysUrl;
  private final Path tokenFile;
  private final InstantSource clock;
  private final HttpClient http =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  private record Kept(SealingKey key, Instant until) {}

  /** In access order, so the eldest entry is the least recently used. Guarded by itself. */
  private final Map<String, Kept> cache =
      new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Kept> eldest) {
          return size() > MAX_ENTRIES;
        }
      };

  /**
   * @param keysUrl the backend's key endpoint, {@link #keysUrlOf} the ingest's; null for {@link
   *     #OFF}
   * @param tokenFile the version's ingest token, read for every request so a new one is used at
   *     once
   * @param clock what the hour a key is kept is counted on
   */
  public AuditKeys(URI keysUrl, Path tokenFile, InstantSource clock) {
    this.keysUrl = keysUrl;
    this.tokenFile = tokenFile;
    this.clock = clock;
  }

  /**
   * The key endpoint on the ingest's own port: the ingest's URL with its last path segment {@code
   * keys}, as RFC 3986 resolves the reference {@code keys} against it.
   *
   * <p>http://backend.ns.svc:8085/v1/audit/events gives http://backend.ns.svc:8085/v1/audit/keys
   */
  public static URI keysUrlOf(URI ingestUrl) {
    return ingestUrl.resolve("keys");
  }

  public boolean enabled() {
    return keysUrl != null;
  }

  /**
   * From the cache, else from the backend. AuditKeyUnavailableException for anything but a usable
   * 200.
   *
   * @throws AuditKeyUnavailableException any status but 200, a 200 that is no key of the scheme
   *     (not JSON, another algorithm than {@value AuditSeal#ALGORITHM}, a key that is not standard
   *     base64 with its padding, a key id or a key {@link SealingKey#of} refuses, either missing),
   *     or no answer at all; and, without asking, a name UTF-8 cannot encode; its message is the
   *     status or the failure's type, never the subject
   * @throws IllegalStateException on {@link #OFF}: a pod without an ingest has no backend to ask
   */
  public SealingKey keyOf(String space, String airlock, String version, String subject) {
    if (!enabled()) {
      throw new IllegalStateException("no ingest, so no audit keys");
    }
    SealingKey kept = kept(subject);
    if (kept != null) return kept;
    SealingKey asked = ask(space, airlock, version, subject);
    synchronized (cache) {
      cache.put(subject, new Kept(asked, clock.instant().plus(KEPT)));
    }
    return asked;
  }

  private SealingKey kept(String subject) {
    synchronized (cache) {
      Kept kept = cache.get(subject);
      if (kept == null) return null;
      if (clock.instant().isBefore(kept.until())) return kept.key();
      cache.remove(subject);
      return null;
    }
  }

  private SealingKey ask(String space, String airlock, String version, String subject) {
    // The body is sent as UTF-8, where a character it cannot encode, an unpaired surrogate, is
    // written as ?: the subject could then name another person, whose key the backend would answer
    if (!Stream.of(space, airlock, version, subject).allMatch(AuditKeys::encodable)) {
      throw unavailable("the backend was not asked: a name is not UTF-8 text");
    }
    ObjectNode body = JSON.createObjectNode();
    body.put("space", space);
    body.put("airlock", airlock);
    body.put("version", version);
    body.put("subject", subject);
    HttpResponse<String> response;
    try {
      response =
          http.send(
              HttpRequest.newBuilder(keysUrl)
                  .timeout(Duration.ofSeconds(10))
                  .header("Authorization", "Bearer " + Files.readString(tokenFile).strip())
                  .header("Content-Type", "application/json")
                  .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
                  .build(),
              HttpResponse.BodyHandlers.ofString());
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw unavailable("the backend could not be asked: " + typeOf(interrupted));
    } catch (IOException | RuntimeException failed) {
      // The type alone: a message could quote the token file's path or what the backend said
      throw unavailable("the backend could not be asked: " + typeOf(failed));
    }
    if (response.statusCode() != 200) {
      throw unavailable("the backend answered " + response.statusCode());
    }
    SealingKey key = usable(response.body());
    if (key == null) {
      throw unavailable("the backend answered 200 with no usable key");
    }
    return key;
  }

  /** The answer's key, or null when it is none: the answer's text is never quoted. */
  private static SealingKey usable(String answer) {
    try {
      JsonNode key = JSON.readTree(answer);
      if (!AuditSeal.ALGORITHM.equals(string(key, "algorithm"))) return null;
      String publicKey = string(key, "public_key");
      // The JDK's decoder also takes a key without its padding, which the contract is not
      if (publicKey == null || !PADDED_BASE64.matcher(publicKey).matches()) return null;
      return SealingKey.of(string(key, "key_id"), Base64.getDecoder().decode(publicKey));
    } catch (RuntimeException notAKey) {
      return null;
    }
  }

  /** A name the request can carry as it is: null too, which the backend refuses itself. */
  private static boolean encodable(String name) {
    return name == null || StandardCharsets.UTF_8.newEncoder().canEncode(name);
  }

  private static String string(JsonNode object, String field) {
    JsonNode value = object.path(field);
    return value.isString() ? value.asString() : null;
  }

  private static String typeOf(Throwable failure) {
    return failure.getClass().getSimpleName();
  }

  /** No cause: what the backend answered, which could name the person, stays out of the log. */
  private static AuditKeyUnavailableException unavailable(String why) {
    return new AuditKeyUnavailableException(why);
  }
}
