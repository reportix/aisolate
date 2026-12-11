package com.reportix.aisolate.airlock.domain.connector;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.reportix.aisolate.airlock.domain.connector.TokenExchange.Exchanged;
import com.reportix.aisolate.airlock.domain.connector.TokenExchange.Failed;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The exchanged tokens of a connector's pod, in its memory alone (Decision 7): keyed by the SHA-256
 * of the person's token and the tool server's id, so a question with three calls costs one
 * exchange; each held until {@link #MARGIN} before the earlier of the exchanged token's end and the
 * person's own, so none outlives the person's token, or until the tool server refuses it ({@link
 * Grant#refuse}); at most {@code capacity} people, past which the entry that ends soonest goes. A
 * failed exchange is not kept, so a person whose session is back is not held refused. A pod that
 * restarts starts with none.
 *
 * <p>No lock is held while the identity provider is asked: two requests of one person with nothing
 * kept each exchange, and the later one kept replaces the earlier, which is still valid for the
 * request that holds it.
 */
public final class ExchangedTokens {

  /** The most people whose grants are kept: this plan's bound, the design asks for one. */
  public static final int CAPACITY = 1024;

  /**
   * How long before a token's end its grant stops being handed out: a request given a grant at its
   * last moment would reach the tool server with a token already expired. It governs keeping alone:
   * a grant exchanged just now whose end, less the margin, has already passed (a person's token
   * within its last five seconds) still serves the one request it was exchanged for, and is not
   * kept, so the next request exchanges anew.
   */
  public static final Duration MARGIN = Duration.ofSeconds(5);

  private final TokenExchange exchange;
  private final String toolServer;
  private final int capacity;
  private final InstantSource clock;
  private final Map<Key, Grant> grants = new ConcurrentHashMap<>();
  private final Object eviction = new Object();

  /**
   * @param toolServer the tool server's id, half of every key
   * @param capacity the most people kept, {@link #CAPACITY} in a pod
   */
  public ExchangedTokens(
      TokenExchange exchange, String toolServer, int capacity, InstantSource clock) {
    if (capacity < 1) {
      throw new IllegalArgumentException("a store of exchanged tokens holds at least one");
    }
    this.exchange = exchange;
    this.toolServer = toolServer;
    this.capacity = capacity;
    this.clock = clock;
  }

  /**
   * What {@link #held} gives a request: a grant, or the exchange's word.
   *
   * @param grant null when the exchange failed
   * @param kept whether the grant was one kept from an earlier request, so no exchange was made
   * @param error the exchange's word when it failed, else null
   */
  public record Held(Grant grant, boolean kept, ConnectorError error) {}

  /**
   * The person's grant, kept or exchanged now; error set when the exchange failed.
   *
   * @param personToken the person's token, as the lending entry received it
   * @param personExpiry its {@code exp}; null when it has none, and only the exchanged token's
   *     bounds the grant
   */
  public Held held(String personToken, Instant personExpiry) {
    Key key = new Key(sha256(personToken), toolServer);
    Instant now = clock.instant();
    Grant kept = grants.get(key);
    if (kept != null) {
      // A token the tool server refused is no grant, however long it has left
      if (!kept.refused() && now.isBefore(kept.until())) {
        return new Held(kept, true, null);
      }
      grants.remove(key, kept);
    }
    return switch (exchange.exchange(personToken)) {
      case Failed failed -> new Held(null, false, failed.error());
      case Exchanged exchanged -> {
        Grant grant = new Grant(exchanged.token(), until(exchanged.expiresAt(), personExpiry));
        // A grant already past its end serves this request alone: kept, it would be exchanged
        // anew by the next one anyway, and take the place of someone else's
        if (now.isBefore(grant.until())) {
          grants.put(key, grant);
          evictPastCapacity();
        }
        yield new Held(grant, false, null);
      }
    };
  }

  /** The keys held now: what a heap dump of the store shows of the people in it. */
  Set<Key> keys() {
    return Set.copyOf(grants.keySet());
  }

  /** How many people are held, never who. */
  @Override
  public String toString() {
    return "ExchangedTokens[toolServer=" + toolServer + ", held=" + grants.size() + "]";
  }

  /**
   * A store's key: the person's token's SHA-256, lower-case hex, and the tool server's id; never
   * the token itself.
   */
  record Key(String tokenSha256, String toolServer) {}

  private static Instant until(Instant exchangedExpiry, Instant personExpiry) {
    Instant end =
        personExpiry != null && personExpiry.isBefore(exchangedExpiry)
            ? personExpiry
            : exchangedExpiry;
    return end.minus(MARGIN);
  }

  /**
   * Drops the entries that end soonest until the store is within its bound. Under a lock, so that
   * two requests past the bound at once do not both scan and drop two entries for one.
   */
  private void evictPastCapacity() {
    if (grants.size() <= capacity) {
      return;
    }
    synchronized (eviction) {
      while (grants.size() > capacity) {
        Map.Entry<Key, Grant> soonest = null;
        for (Map.Entry<Key, Grant> entry : grants.entrySet()) {
          if (soonest == null || entry.getValue().until().isBefore(soonest.getValue().until())) {
            soonest = entry;
          }
        }
        if (soonest == null) {
          return;
        }
        grants.remove(soonest.getKey(), soonest.getValue());
      }
    }
  }

  private static String sha256(String token) {
    try {
      return HexFormat.of()
          .formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      // Every JVM provides SHA-256
      throw new IllegalStateException(e);
    }
  }
}
