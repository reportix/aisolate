package com.reportix.aisolate.backend.domain.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.conversation.MemoryKeys.InUse;
import com.reportix.aisolate.backend.domain.personkey.PersonKey;
import com.reportix.aisolate.backend.domain.personkey.PersonKeyDirectory;
import com.reportix.aisolate.backend.domain.personkey.PersonKeyRepository;
import com.reportix.aisolate.backend.infrastructure.keys.CreatedKey;
import com.reportix.aisolate.backend.infrastructure.keys.KeyPurpose;
import com.reportix.aisolate.backend.infrastructure.keys.KeyService;
import com.reportix.aisolate.backend.infrastructure.keys.KeyServiceUnavailableException;
import com.reportix.aisolate.backend.infrastructure.keys.KeyUnreadableException.Reason;
import com.reportix.aisolate.backend.infrastructure.keys.SecretKeyService;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.config.FixedRateTask;
import org.springframework.scheduling.config.IntervalTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.support.TransactionOperations;

@SpringBootTest(classes = BackendApplication.class)
@ContextConfiguration(initializers = BackendTestConfig.class)
@ExtendWith(OutputCaptureExtension.class)
class MemoryKeysIntegrationTest {

  /** Another master key, the bytes 20 to 3f: what a Secret generated again holds. */
  private static final String ANOTHER_MASTER_KEY = "ICEiIyQlJicoKSorLC0uLzAxMjM0NTY3ODk6Ozw9Pj8=";

  /** How long a test of several callers waits for one of them before it fails. */
  private static final long PATIENCE_SECONDS = 60;

  @Autowired PersonKeyRepository repository;
  @Autowired JdbcClient db;
  @Autowired TransactionOperations transactions;
  @Autowired ScheduledTaskHolder scheduler;

  private final WatchedKeyService keyService = new WatchedKeyService();
  private final MovingClock clock = new MovingClock(Instant.parse("2026-12-03T10:00:00Z"));
  private final MeterRegistry meters = new SimpleMeterRegistry();

  /**
   * The {@code secret} key service on the tests' master key, counting its unwraps. Told to, it
   * fails every call but {@code provider()} with the failure it is given, or makes no key before as
   * many callers as a barrier counts have asked for one.
   */
  private static final class WatchedKeyService implements KeyService {

    private final KeyService served = new SecretKeyService(BackendTestConfig.AUDIT_KEY, false);
    final AtomicInteger unwraps = new AtomicInteger();
    final AtomicReference<RuntimeException> failure = new AtomicReference<>();
    volatile CyclicBarrier creators;

    @Override
    public String provider() {
      return served.provider();
    }

    @Override
    public String masterKeyRef() {
      failIfTold();
      return served.masterKeyRef();
    }

    @Override
    public CreatedKey createKeyPair(String subject, KeyPurpose purpose) {
      failIfTold();
      return served.createKeyPair(subject, purpose);
    }

    @Override
    public CreatedKey createDataKey(String subject, KeyPurpose purpose) {
      failIfTold();
      meetTheOtherCreators();
      return served.createDataKey(subject, purpose);
    }

    @Override
    public byte[] unwrap(
        String subject, KeyPurpose purpose, byte[] wrappedKey, String masterKeyRef) {
      unwraps.incrementAndGet();
      failIfTold();
      return served.unwrap(subject, purpose, wrappedKey, masterKeyRef);
    }

    private void failIfTold() {
      RuntimeException told = failure.get();
      if (told != null) {
        throw told;
      }
    }

    private void meetTheOtherCreators() {
      CyclicBarrier barrier = creators;
      if (barrier == null) {
        return;
      }
      try {
        barrier.await(PATIENCE_SECONDS, TimeUnit.SECONDS);
      } catch (InterruptedException | BrokenBarrierException | TimeoutException e) {
        throw new IllegalStateException("not every caller reached the key service", e);
      }
    }
  }

  /** A clock that stands still until the test moves it. */
  private static final class MovingClock extends Clock {

    private volatile Instant now;

    MovingClock(Instant start) {
      this.now = start;
    }

    void move(Duration by) {
      now = now.plus(by);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      throw new UnsupportedOperationException("the test's clock keeps UTC");
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  private static String subject() {
    return "s-" + UUID.randomUUID();
  }

  private static String keyId() {
    return "pk_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
  }

  /** The directory on the test's key service, as the memory keys under test see it. */
  private PersonKeyDirectory directory() {
    return new PersonKeyDirectory(repository, keyService);
  }

  private MemoryKeys memoryKeys() {
    return memoryKeys(MemoryKeys.MAX_PEOPLE);
  }

  private MemoryKeys memoryKeys(int maxPeople) {
    return new MemoryKeys(directory(), meters, clock, MemoryKeys.KEPT, maxPeople);
  }

  private long rowsOf(String subject, KeyPurpose purpose) {
    return db.sql("SELECT count(*) FROM person_keys WHERE subject = ? AND purpose = ?")
        .params(subject, purpose.wire())
        .query(Long.class)
        .single();
  }

  private PersonKey memoryKeyOf(String subject) {
    return repository.find(subject, KeyPurpose.MEMORY).orElseThrow();
  }

  private double replaced() {
    return meters.get("aisolate.conversations.keys.replaced").counter().count();
  }

  @Test
  void givenANewPerson_whenTheirKeyIsAsked_thenOneMemoryKeyOf32Bytes() {
    // Arrange
    String subject = subject();

    // Act
    InUse inUse = memoryKeys().of(subject);

    // Assert: the key the person's row wraps
    PersonKey stored = memoryKeyOf(subject);
    assertThat(inUse.key().getEncoded()).hasSize(32).isEqualTo(directory().unwrap(stored));
    assertThat(inUse.key().getAlgorithm()).isEqualTo("AES");
    assertThat(inUse.keyId()).isEqualTo(stored.keyId());
    assertThat(rowsOf(subject, KeyPurpose.MEMORY)).isEqualTo(1);
    assertThat(rowsOf(subject, KeyPurpose.AUDIT_TEXT)).isZero();
  }

  @Test
  void givenEightFirstOpensAtOnce_whenAsked_thenOneRowAndOneKey() throws Exception {
    // Arrange: eight callers released by one latch, and a key service that makes no key before all
    // eight have asked it for one: each has then found the key neither in memory nor in the table
    String subject = subject();
    keyService.creators = new CyclicBarrier(8);
    MemoryKeys memoryKeys = memoryKeys();
    CountDownLatch go = new CountDownLatch(1);
    Callable<InUse> ask =
        () -> {
          go.await();
          return memoryKeys.of(subject);
        };

    // Act: a caller that does not come back fails the test, at the barrier or here; none hangs it
    List<InUse> answers = new ArrayList<>();
    ExecutorService pool = Executors.newFixedThreadPool(8);
    try {
      List<Future<InUse>> asked = new ArrayList<>();
      for (int caller = 0; caller < 8; caller++) {
        asked.add(pool.submit(ask));
      }
      go.countDown();
      for (Future<InUse> answer : asked) {
        answers.add(answer.get(PATIENCE_SECONDS, TimeUnit.SECONDS));
      }
    } finally {
      pool.shutdownNow();
    }

    // Assert
    assertThat(rowsOf(subject, KeyPurpose.MEMORY)).isEqualTo(1);
    assertThat(answers).hasSize(8);
    assertThat(answers.stream().map(InUse::key).distinct()).hasSize(1);
    assertThat(answers.stream().map(InUse::keyId).distinct())
        .containsExactly(memoryKeyOf(subject).keyId());
  }

  @Test
  void givenAKeyUnwrappedFourMinutesAgo_whenAsked_thenTheKeyServiceIsNotAsked() {
    // Arrange
    String subject = subject();
    MemoryKeys memoryKeys = memoryKeys();
    InUse unwrapped = memoryKeys.of(subject);
    clock.move(Duration.ofMinutes(4));

    // Act
    InUse again = memoryKeys.of(subject);

    // Assert
    assertThat(keyService.unwraps).hasValue(1);
    assertThat(again).isEqualTo(unwrapped);
  }

  @Test
  void givenFiveMinutesPassed_whenAsked_thenUnwrappedAgain() {
    // Arrange: used a second before its time, which does not keep it longer
    String subject = subject();
    MemoryKeys memoryKeys = memoryKeys();
    InUse unwrapped = memoryKeys.of(subject);
    clock.move(Duration.ofMinutes(5).minusSeconds(1));
    memoryKeys.of(subject);
    clock.move(Duration.ofSeconds(1));

    // Act
    InUse again = memoryKeys.of(subject);

    // Assert
    assertThat(keyService.unwraps).hasValue(2);
    assertThat(again).isEqualTo(unwrapped);
  }

  @ParameterizedTest
  @CsvSource({"PT4M59S, 1", "PT5M, 0"})
  void givenNoOneAsksAgain_whenMemoryIsSwept_thenTheKeyIsHeldFiveMinutesAndNoLonger(
      Duration later, int held) {
    // Arrange: a key nobody asks for again leaves memory all the same
    MemoryKeys memoryKeys = memoryKeys();
    memoryKeys.of(subject());
    clock.move(later);

    // Act
    memoryKeys.forgetExpired();

    // Assert
    assertThat(memoryKeys.held()).isEqualTo(held);
  }

  @Test
  void givenTheBackend_whenStarted_thenItsMemoryKeysAreSweptEverySecond() {
    // Arrange: the sweep above is what lets a key leave while no one asks for one

    // Act
    List<IntervalTask> sweeps =
        scheduler.getScheduledTasks().stream()
            .map(ScheduledTask::getTask)
            .filter(task -> task.toString().equals(MemoryKeys.class.getName() + ".forgetExpired"))
            .map(IntervalTask.class::cast)
            .toList();

    // Assert: at a fixed rate, which with virtual threads runs on a thread of its own, where a
    // fixed delay waits for the scheduler's one thread, behind the retention jobs and the resync
    assertThat(sweeps)
        .singleElement()
        .isInstanceOf(FixedRateTask.class)
        .extracting(IntervalTask::getIntervalDuration)
        .isEqualTo(Duration.ofSeconds(1));
  }

  @Test
  void givenMorePeopleThanTheBound_whenAsked_thenTheOneUnwrappedLongestAgoGoes() {
    // Arrange: room for three people's keys, and four people asked one after the other
    MemoryKeys memoryKeys = memoryKeys(3);
    List<String> people = Stream.generate(MemoryKeysIntegrationTest::subject).limit(4).toList();
    people.forEach(memoryKeys::of);
    int unwrapsOfFour = keyService.unwraps.get();

    // Act
    memoryKeys.of(people.get(0));
    int afterTheFirst = keyService.unwraps.get();
    memoryKeys.of(people.get(3));
    int afterTheFourth = keyService.unwraps.get();

    // Assert
    assertThat(unwrapsOfFour).isEqualTo(4);
    assertThat(afterTheFirst).isEqualTo(5);
    assertThat(afterTheFourth).isEqualTo(5);
  }

  @Test
  void givenTheKeyServiceIsDown_whenAsked_thenUnavailableAndNothingIsReplaced(
      CapturedOutput output) {
    // Arrange: a person whose key was made while the key service served, and is not in memory
    String subject = subject();
    PersonKey before = directory().getOrCreate(subject, KeyPurpose.MEMORY);
    keyService.failure.set(new KeyServiceUnavailableException("the key service is down", null));

    // Act
    var asked = assertThatThrownBy(() -> memoryKeys().of(subject));

    // Assert: the key may open once the key service is back
    asked.isInstanceOf(KeyServiceUnavailableException.class);
    assertNothingReplaced(subject, before, output);
  }

  @ParameterizedTest
  @MethodSource("otherFailures")
  void givenTheKeyServiceFailsAnotherWay_whenAsked_thenThatFailureAndNothingIsReplaced(
      RuntimeException failure, CapturedOutput output) {
    // Arrange
    String subject = subject();
    PersonKey before = directory().getOrCreate(subject, KeyPurpose.MEMORY);
    keyService.failure.set(failure);

    // Act
    var asked = assertThatThrownBy(() -> memoryKeys().of(subject));

    // Assert: a failure that says nothing of the key replaces nothing, whatever its kind
    asked.isSameAs(failure);
    assertNothingReplaced(subject, before, output);
  }

  /**
   * The JDK's fault as the {@code secret} provider reports it, and a failure no key service names.
   */
  static Stream<Arguments> otherFailures() {
    return Stream.of(
        arguments(
            named("the JDK's fault", new IllegalStateException("the key cannot be unwrapped"))),
        arguments(
            named(
                "a failure of no kind a key service names",
                new RuntimeException("the connection was reset"))));
  }

  private void assertNothingReplaced(String subject, PersonKey before, CapturedOutput output) {
    assertThat(rowsOf(subject, KeyPurpose.MEMORY)).isEqualTo(1);
    assertThat(memoryKeyOf(subject)).usingRecursiveComparison().isEqualTo(before);
    assertThat(replaced()).isZero();
    assertThat(output.getAll()).doesNotContain("memory key " + before.keyId());
  }

  @Test
  void givenAKeyWrappedUnderAnotherMasterKey_whenAsked_thenANewKeyTakesItsPlace(
      CapturedOutput output) {
    // Arrange: the person's key as a backend on another master key wrapped it, before the Secret
    // was generated again
    String subject = subject();
    CreatedKey wrappedElsewhere =
        new SecretKeyService(ANOTHER_MASTER_KEY, false).createDataKey(subject, KeyPurpose.MEMORY);
    String stale = keyId();
    repository.insertIfAbsent(
        stale, subject, KeyPurpose.MEMORY, wrappedElsewhere, SecretKeyService.PROVIDER);

    // Act
    InUse inUse = memoryKeys().of(subject);

    // Assert
    assertReplaced(subject, stale, Reason.KEY_CHANGED, inUse, output);
  }

  @Test
  void givenADamagedMemoryKey_whenAsked_thenANewKeyTakesItsPlace(CapturedOutput output) {
    // Arrange: the person's key with one byte of its tag flipped
    String subject = subject();
    PersonKey made = directory().getOrCreate(subject, KeyPurpose.MEMORY);
    byte[] damaged = made.wrappedKey().clone();
    damaged[damaged.length - 1] ^= 1;
    db.sql("UPDATE person_keys SET wrapped_key = ? WHERE key_id = ?")
        .params(damaged, made.keyId())
        .update();

    // Act
    InUse inUse = memoryKeys().of(subject);

    // Assert
    assertReplaced(subject, made.keyId(), Reason.DAMAGED, inUse, output);
  }

  private void assertReplaced(
      String subject, String stale, Reason reason, InUse inUse, CapturedOutput output) {
    PersonKey now = memoryKeyOf(subject);
    assertThat(rowsOf(subject, KeyPurpose.MEMORY)).isEqualTo(1);
    assertThat(now.keyId()).isNotEqualTo(stale).isEqualTo(inUse.keyId());
    assertThat(now.masterKeyRef()).isEqualTo(BackendTestConfig.AUDIT_KEY_REF);
    assertThat(inUse.key().getEncoded()).isEqualTo(directory().unwrap(now));
    assertThat(replaced()).isEqualTo(1);
    // the stale key's id and the reason, never the person
    assertThat(output.getAll())
        .contains("memory key " + stale + " did not open (" + reason + "): replaced")
        .doesNotContain(subject);
  }

  // What reading a person's history asks for: the key they have, never one made or replaced

  @Test
  void givenANewPerson_whenTheirExistingKeyIsAsked_thenNoneAndNoKeyMade() {
    // Arrange
    String subject = subject();

    // Act
    var existing = memoryKeys().existing(subject);

    // Assert
    assertThat(existing).isEmpty();
    assertThat(rowsOf(subject, KeyPurpose.MEMORY)).isZero();
    assertThat(keyService.unwraps).hasValue(0);
  }

  @Test
  void givenAKeyThatOpens_whenTheirExistingKeyIsAsked_thenThatKeyAndHeldInMemory() {
    // Arrange
    String subject = subject();
    PersonKey made = directory().getOrCreate(subject, KeyPurpose.MEMORY);
    MemoryKeys memoryKeys = memoryKeys();

    // Act
    var existing = memoryKeys.existing(subject);

    // Assert: in memory as a question's key is, so the question that follows unwraps nothing
    assertThat(existing)
        .hasValueSatisfying(inUse -> {
          assertThat(inUse.keyId()).isEqualTo(made.keyId());
          assertThat(inUse.key().getEncoded()).isEqualTo(directory().unwrap(made));
        });
    int unwraps = keyService.unwraps.get();
    assertThat(memoryKeys.of(subject)).isEqualTo(existing.orElseThrow());
    assertThat(keyService.unwraps).hasValue(unwraps);
  }

  @Test
  void givenAKeyAQuestionUnwrapped_whenTheirExistingKeyIsAsked_thenFromMemory() {
    // Arrange
    String subject = subject();
    MemoryKeys memoryKeys = memoryKeys();
    InUse asked = memoryKeys.of(subject);

    // Act
    var existing = memoryKeys.existing(subject);

    // Assert
    assertThat(existing).contains(asked);
    assertThat(keyService.unwraps).hasValue(1);
  }

  /** A key wrapped under another master key, and one whose bytes are damaged: neither opens. */
  static Stream<Arguments> keysThatDoNotOpen() {
    return Stream.of(
        arguments(named("wrapped under another master key", Reason.KEY_CHANGED)),
        arguments(named("damaged", Reason.DAMAGED)));
  }

  @ParameterizedTest
  @MethodSource("keysThatDoNotOpen")
  void givenAKeyThatDoesNotOpen_whenTheirExistingKeyIsAsked_thenNoneAndNothingReplaced(
      Reason reason, CapturedOutput output) {
    // Arrange
    String subject = subject();
    PersonKey before = keyThatDoesNotOpen(subject, reason);
    MemoryKeys memoryKeys = memoryKeys();

    // Act
    var existing = memoryKeys.existing(subject);

    // Assert: the key stays for the person's next question, and is not held in memory
    assertThat(existing).isEmpty();
    assertThat(rowsOf(subject, KeyPurpose.MEMORY)).isEqualTo(1);
    assertThat(memoryKeyOf(subject)).usingRecursiveComparison().isEqualTo(before);
    assertThat(replaced()).isZero();
    assertThat(memoryKeys.held()).isZero();
    assertThat(output.getAll())
        .contains(
            "memory key "
                + before.keyId()
                + " did not open ("
                + reason
                + "): left for its person's next question")
        .doesNotContain(subject);
  }

  @Test
  void givenTheKeyServiceIsDown_whenTheirExistingKeyIsAsked_thenUnavailableAndNothingIsReplaced(
      CapturedOutput output) {
    // Arrange
    String subject = subject();
    PersonKey before = directory().getOrCreate(subject, KeyPurpose.MEMORY);
    keyService.failure.set(new KeyServiceUnavailableException("the key service is down", null));

    // Act
    var asked = assertThatThrownBy(() -> memoryKeys().existing(subject));

    // Assert
    asked.isInstanceOf(KeyServiceUnavailableException.class);
    assertNothingReplaced(subject, before, output);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void givenACallerInATransaction_whenTheirExistingKeyIsAsked_thenRefused(boolean inMemory) {
    // Arrange
    String subject = subject();
    MemoryKeys memoryKeys = memoryKeys();
    if (inMemory) {
      memoryKeys.of(subject);
    }

    // Act
    var asked =
        assertThatThrownBy(
            () -> transactions.executeWithoutResult(tx -> memoryKeys.existing(subject)));

    // Assert
    asked.isInstanceOf(IllegalStateException.class).hasMessageContaining("transaction");
  }

  /** The person's memory key, made so that the present key service says it does not open. */
  private PersonKey keyThatDoesNotOpen(String subject, Reason reason) {
    if (reason == Reason.KEY_CHANGED) {
      CreatedKey wrappedElsewhere =
          new SecretKeyService(ANOTHER_MASTER_KEY, false).createDataKey(subject, KeyPurpose.MEMORY);
      repository.insertIfAbsent(
          keyId(), subject, KeyPurpose.MEMORY, wrappedElsewhere, SecretKeyService.PROVIDER);
      return memoryKeyOf(subject);
    }
    PersonKey made = directory().getOrCreate(subject, KeyPurpose.MEMORY);
    byte[] damaged = made.wrappedKey().clone();
    damaged[damaged.length - 1] ^= 1;
    db.sql("UPDATE person_keys SET wrapped_key = ? WHERE key_id = ?")
        .params(damaged, made.keyId())
        .update();
    return memoryKeyOf(subject);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void givenACallerInATransaction_whenAsked_thenRefused(boolean inMemory) {
    // Arrange: refused whether or not the key is in memory, so that a caller meets the refusal at
    // its first call and not the first time a key has left memory
    String subject = subject();
    MemoryKeys memoryKeys = memoryKeys();
    if (inMemory) {
      memoryKeys.of(subject);
    }

    // Act
    var asked =
        assertThatThrownBy(() -> transactions.executeWithoutResult(tx -> memoryKeys.of(subject)));

    // Assert
    asked.isInstanceOf(IllegalStateException.class).hasMessageContaining("transaction");
    assertThat(rowsOf(subject, KeyPurpose.MEMORY)).isEqualTo(inMemory ? 1 : 0);
  }

  @Test
  void givenAKeyInUse_whenPrinted_thenNoKeyBytes() {
    // Arrange
    InUse inUse = memoryKeys().of(subject());
    byte[] bytes = inUse.key().getEncoded();

    // Act
    String printed = inUse.toString();

    // Assert: nor the key's hash code, which its bytes make and which a record prints by default
    String lower = printed.toLowerCase(Locale.ROOT);
    assertThat(lower.contains(HexFormat.of().formatHex(bytes))).as("the key in hex").isFalse();
    assertThat(printed.contains(Base64.getEncoder().encodeToString(bytes)))
        .as("the key in Base64")
        .isFalse();
    assertThat(printed.contains(Arrays.toString(bytes))).as("the key's bytes").isFalse();
    assertThat(lower.contains("@" + Integer.toHexString(inUse.key().hashCode())))
        .as("the key's hash code")
        .isFalse();
    assertThat(printed).contains(inUse.keyId());
  }
}
