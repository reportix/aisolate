package com.reportix.aisolate.airlock.domain.connector;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.domain.connector.ExchangedTokens.Held;
import com.reportix.aisolate.airlock.domain.connector.TokenExchange.Exchanged;
import com.reportix.aisolate.airlock.domain.connector.TokenExchange.Failed;
import com.reportix.aisolate.airlock.domain.connector.TokenExchange.Outcome;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The store of a connector's exchanged tokens: one exchange per person and tool server until the
 * earlier of the two tokens' ends, less the margin; a failure never kept; a bound that drops the
 * entry ending soonest; and no token in a key or a printed value. No test shows a token: they are
 * compared, never asserted equal, so a failure cannot print one.
 */
class ExchangedTokensTest {

  private static final Instant NOW = Instant.parse("2026-12-11T09:00:00Z");

  private static final String TOOL_SERVER = "archive";

  private static final String ERIC = "eyJhbGciOiJSUzI1NiJ9.erics-token.signature";

  private static final String DANA = "eyJhbGciOiJSUzI1NiJ9.danas-token.signature";

  private static final Instant ERICS_EXPIRY = NOW.plus(Duration.ofMinutes(5));

  /** The tokens the fake exchange gives, by the subject token it was given. */
  private final Map<String, String> issuedFor = new ConcurrentHashMap<>();

  private final Clock clock = new Clock(NOW);

  @Test
  void givenAPersonsFirstRequest_whenHeld_thenExchangedAndKept() {
    // Arrange
    Exchange exchange = new Exchange(subject -> issued(subject, NOW.plus(Duration.ofMinutes(10))));
    ExchangedTokens store = new ExchangedTokens(exchange, TOOL_SERVER, 3, clock);

    // Act
    Held held = store.held(ERIC, ERICS_EXPIRY);

    // Assert: exchanged now, so not one kept from before
    assertThat(held.kept()).isFalse();
    assertThat(held.error()).isNull();
    assertThat(held.grant().token().equals(issuedFor.get(ERIC))).as("the token exchanged").isTrue();
    assertThat(exchange.calls()).isEqualTo(1);
    assertThat(store.keys()).hasSize(1);
  }

  @Test
  void givenAPersonsFirstRequest_whenHeldAgain_thenKeptWithoutAnotherExchange() {
    // Arrange
    Exchange exchange = new Exchange(subject -> issued(subject, NOW.plus(Duration.ofMinutes(10))));
    ExchangedTokens store = new ExchangedTokens(exchange, TOOL_SERVER, 3, clock);
    Held first = store.held(ERIC, ERICS_EXPIRY);
    clock.set(NOW.plusSeconds(30));

    // Act
    Held again = store.held(ERIC, ERICS_EXPIRY);

    // Assert: a question with three calls costs one exchange
    assertThat(again.kept()).isTrue();
    assertThat(again.error()).isNull();
    assertThat(again.grant()).isSameAs(first.grant());
    assertThat(exchange.calls()).isEqualTo(1);
  }

  static Stream<Arguments> twoPeople() {
    return Stream.of(
        arguments(named("eric and dana", List.of(ERIC, DANA))),
        // The key is the whole token's hash: no prefix or length of it stands for the person
        arguments(
            named(
                "two tokens that differ in their last character",
                List.of(
                    ERIC.substring(0, ERIC.length() - 1) + "a",
                    ERIC.substring(0, ERIC.length() - 1) + "b"))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("twoPeople")
  void givenTwoPeople_whenEachIsHeld_thenEachHasItsOwnGrant(List<String> people) {
    // Arrange
    Exchange exchange = new Exchange(subject -> issued(subject, NOW.plus(Duration.ofMinutes(10))));
    ExchangedTokens store = new ExchangedTokens(exchange, TOOL_SERVER, 3, clock);

    // Act
    Held first = store.held(people.get(0), ERICS_EXPIRY);
    Held second = store.held(people.get(1), ERICS_EXPIRY);

    // Assert
    assertThat(second.kept()).isFalse();
    assertThat(second.grant()).isNotSameAs(first.grant());
    assertThat(first.grant().token().equals(issuedFor.get(people.get(0))))
        .as("the first person's token")
        .isTrue();
    assertThat(second.grant().token().equals(issuedFor.get(people.get(1))))
        .as("the second person's token")
        .isTrue();
    assertThat(exchange.calls()).isEqualTo(2);
    assertThat(store.keys()).hasSize(2);
  }

  /** The two expiries a grant is held under, and the one that bounds it. */
  record Expiries(Duration exchanged, Duration person, Duration bound) {}

  static Stream<Arguments> expiries() {
    return Stream.of(
        arguments(
            named(
                "an exchanged token that outlives the person's",
                new Expiries(
                    Duration.ofMinutes(10), Duration.ofMinutes(5), Duration.ofMinutes(5)))),
        arguments(
            named(
                "an exchanged token that ends first",
                new Expiries(
                    Duration.ofMinutes(2), Duration.ofMinutes(5), Duration.ofMinutes(2)))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("expiries")
  void givenTwoExpiries_whenHeld_thenUntilIsFiveSecondsBeforeTheEarlier(Expiries expiries) {
    // Arrange
    Exchange exchange = new Exchange(subject -> issued(subject, NOW.plus(expiries.exchanged())));
    ExchangedTokens store = new ExchangedTokens(exchange, TOOL_SERVER, 3, clock);

    // Act
    Held held = store.held(ERIC, NOW.plus(expiries.person()));

    // Assert: never past the person's own token, nor past the one the server will accept
    assertThat(held.grant().until())
        .isEqualTo(NOW.plus(expiries.bound()).minus(ExchangedTokens.MARGIN));
    assertThat(ExchangedTokens.MARGIN).isEqualTo(Duration.ofSeconds(5));
  }

  @Test
  void givenAGrantPastItsUntil_whenHeld_thenExchangedAnew() {
    // Arrange
    Exchange exchange = new Exchange(subject -> issued(subject, NOW.plus(Duration.ofMinutes(10))));
    ExchangedTokens store = new ExchangedTokens(exchange, TOOL_SERVER, 3, clock);
    Held first = store.held(ERIC, ERICS_EXPIRY);
    clock.set(first.grant().until());

    // Act
    Held again = store.held(ERIC, ERICS_EXPIRY.plus(Duration.ofMinutes(5)));

    // Assert
    assertThat(again.kept()).isFalse();
    assertThat(again.grant()).isNotSameAs(first.grant());
    assertThat(exchange.calls()).isEqualTo(2);
    assertThat(store.keys()).hasSize(1);
  }

  @Test
  void givenAGrantTheToolServerRefused_whenHeldAgain_thenExchangedAnew() {
    // Arrange: the tool server answered the grant's token 401 or 403, long before its end
    Exchange exchange = new Exchange(subject -> issued(subject, NOW.plus(Duration.ofMinutes(10))));
    ExchangedTokens store = new ExchangedTokens(exchange, TOOL_SERVER, 3, clock);
    Held first = store.held(ERIC, ERICS_EXPIRY);
    first.grant().refuse();
    clock.set(NOW.plusSeconds(30));

    // Act
    Held again = store.held(ERIC, ERICS_EXPIRY);

    // Assert: the person is not held to a token the server no longer takes until it ends
    assertThat(again.kept()).isFalse();
    assertThat(again.grant()).isNotSameAs(first.grant());
    assertThat(again.grant().refused()).isFalse();
    assertThat(exchange.calls()).isEqualTo(2);
    assertThat(store.keys()).hasSize(1);
  }

  @Test
  void givenAPersonsTokenWithinTheMargin_whenHeld_thenItsGrantIsUsedOnceAndNotKept() {
    // Arrange: the person's token ends in three seconds, before the margin
    Exchange exchange = new Exchange(subject -> issued(subject, NOW.plus(Duration.ofMinutes(10))));
    ExchangedTokens store = new ExchangedTokens(exchange, TOOL_SERVER, 3, clock);

    // Act
    Held held = store.held(ERIC, NOW.plusSeconds(3));

    // Assert: this request has the token, and the next one asks again rather than take a grant
    // already past its end
    assertThat(held.grant()).isNotNull();
    assertThat(held.error()).isNull();
    assertThat(store.keys()).isEmpty();
  }

  @ParameterizedTest
  @EnumSource(
      value = ConnectorError.class,
      names = {"EXCHANGE_REFUSED", "EXCHANGE_UNREACHABLE"})
  void givenAFailedExchange_whenHeldTwice_thenTwoExchangesAndNothingKept(ConnectorError word) {
    // Arrange
    Exchange exchange = new Exchange(subject -> new Failed(word));
    ExchangedTokens store = new ExchangedTokens(exchange, TOOL_SERVER, 3, clock);

    // Act
    Held first = store.held(ERIC, ERICS_EXPIRY);
    Held second = store.held(ERIC, ERICS_EXPIRY);

    // Assert: a refusal is not remembered, so a person whose session is back is not held refused
    for (Held held : List.of(first, second)) {
      assertThat(held.grant()).isNull();
      assertThat(held.kept()).isFalse();
      assertThat(held.error()).isEqualTo(word);
    }
    assertThat(exchange.calls()).isEqualTo(2);
    assertThat(store.keys()).isEmpty();
  }

  @Test
  void givenAStoreOfThree_whenAFourthPersonIsHeld_thenTheEntryThatEndsSoonestGoes() {
    // Arrange: each person's exchanged token ends as its expiry here says; the second, soonest
    Map<String, Duration> people =
        Map.of(
            "first",
            Duration.ofMinutes(3),
            "second",
            Duration.ofMinutes(1),
            "third",
            Duration.ofMinutes(4));
    Exchange exchange =
        new Exchange(subject ->
            issued(subject, NOW.plus(people.getOrDefault(subject, Duration.ofMinutes(2)))));
    ExchangedTokens store = new ExchangedTokens(exchange, TOOL_SERVER, 3, clock);
    for (String person : List.of("first", "second", "third")) {
      store.held(person, ERICS_EXPIRY);
    }

    // Act
    store.held("fourth", ERICS_EXPIRY);

    // Assert
    assertThat(store.keys()).containsExactlyInAnyOrder(key("first"), key("third"), key("fourth"));
  }

  @Test
  void
      givenTwoThreadsForOnePersonWithNothingKept_whenBothAreHeldAtOnce_thenBothHaveAGrantAndOneEntryIsKept()
          throws Exception {
    // Arrange: each exchange waits for the other, so both are asked before either is kept
    CountDownLatch bothAsked = new CountDownLatch(2);
    Exchange exchange =
        new Exchange(subject -> {
          bothAsked.countDown();
          try {
            bothAsked.await(5, TimeUnit.SECONDS);
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          }
          return issued(subject, NOW.plus(Duration.ofMinutes(10)));
        });
    ExchangedTokens store = new ExchangedTokens(exchange, TOOL_SERVER, 1, clock);
    List<Future<Held>> both = new ArrayList<>();

    // Act
    try (ExecutorService threads = Executors.newFixedThreadPool(2)) {
      both.add(threads.submit(() -> store.held(ERIC, ERICS_EXPIRY)));
      both.add(threads.submit(() -> store.held(ERIC, ERICS_EXPIRY)));
    }

    // Assert: both requests go on, one entry is kept within the bound, and it does not outlive the
    // person's token
    for (Future<Held> held : both) {
      assertThat(held.get().grant()).isNotNull();
      assertThat(held.get().error()).isNull();
    }
    assertThat(store.keys()).containsExactly(key(ERIC));
    Held kept = store.held(ERIC, ERICS_EXPIRY);
    assertThat(kept.kept()).isTrue();
    assertThat(kept.grant()).isIn(both.get(0).get().grant(), both.get(1).get().grant());
    assertThat(kept.grant().until()).isBeforeOrEqualTo(ERICS_EXPIRY.minus(ExchangedTokens.MARGIN));
  }

  @Test
  void givenTheStore_whenItsKeysAreRead_thenEachIsTheTokensSha256AndTheToolServerAndNoToken() {
    // Arrange
    Exchange exchange = new Exchange(subject -> issued(subject, NOW.plus(Duration.ofMinutes(10))));
    ExchangedTokens store = new ExchangedTokens(exchange, TOOL_SERVER, 3, clock);
    store.held(ERIC, ERICS_EXPIRY);

    // Act
    List<ExchangedTokens.Key> keys = List.copyOf(store.keys());

    // Assert: a heap dump or a debugger shows the hash, never the token it is the hash of
    assertThat(keys).containsExactly(key(ERIC));
    assertThat(keys.getFirst().toString().contains(ERIC))
        .as("the key's text holds the token")
        .isFalse();
  }

  @Test
  void givenAHeldGrant_whenTheStoreTheGrantAndTheExchangeArePrinted_thenNoTokenIsPrinted() {
    // Arrange
    Exchange exchange = new Exchange(subject -> issued(subject, NOW.plus(Duration.ofMinutes(10))));
    ExchangedTokens store = new ExchangedTokens(exchange, TOOL_SERVER, 3, clock);
    Held held = store.held(ERIC, ERICS_EXPIRY);
    String issued = issuedFor.get(ERIC);

    // Act
    List<String> printed =
        List.of(
            store.toString(),
            held.toString(),
            held.grant().toString(),
            new Exchanged(issued, NOW).toString());

    // Assert
    for (String text : printed) {
      assertThat(text.contains(issued)).as("a printed value holds the exchanged token").isFalse();
      assertThat(text.contains(ERIC)).as("a printed value holds the person's token").isFalse();
    }
    assertThat(held.grant().toString()).contains(held.grant().until().toString());
    assertThat(new Exchanged(issued, NOW).toString()).contains(NOW.toString());
  }

  /** A token the identity provider gives for that subject, ending then. */
  private Exchanged issued(String subject, Instant expiresAt) {
    String token =
        "eyJhbGciOiJSUzI1NiJ9.exchanged-for-"
            + issuedFor.size()
            + "-"
            + subject.hashCode()
            + ".sig";
    issuedFor.put(subject, token);
    return new Exchanged(token, expiresAt);
  }

  private static ExchangedTokens.Key key(String personToken) {
    try {
      return new ExchangedTokens.Key(
          HexFormat.of()
              .formatHex(MessageDigest.getInstance("SHA-256").digest(personToken.getBytes(UTF_8))),
          TOOL_SERVER);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** An exchange that counts and answers as the test sets. */
  private static final class Exchange implements TokenExchange {

    private final Function<String, Outcome> answer;
    private final AtomicInteger calls = new AtomicInteger();

    Exchange(Function<String, Outcome> answer) {
      this.answer = answer;
    }

    @Override
    public Outcome exchange(String subjectToken) {
      calls.incrementAndGet();
      return answer.apply(subjectToken);
    }

    int calls() {
      return calls.get();
    }
  }

  /** A clock a test moves. */
  private static final class Clock implements InstantSource {

    private final AtomicReference<Instant> now;

    Clock(Instant now) {
      this.now = new AtomicReference<>(now);
    }

    void set(Instant instant) {
      now.set(instant);
    }

    @Override
    public Instant instant() {
      return now.get();
    }
  }
}
