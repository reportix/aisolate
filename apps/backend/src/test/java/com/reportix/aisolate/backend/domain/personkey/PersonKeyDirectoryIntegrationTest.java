package com.reportix.aisolate.backend.domain.personkey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.infrastructure.keys.CreatedKey;
import com.reportix.aisolate.backend.infrastructure.keys.KeyPurpose;
import com.reportix.aisolate.backend.infrastructure.keys.KeyService;
import com.reportix.aisolate.backend.infrastructure.keys.KeyServiceUnavailableException;
import com.reportix.aisolate.backend.infrastructure.keys.KeySubject;
import com.reportix.aisolate.backend.infrastructure.keys.KeyUnreadableException;
import com.reportix.aisolate.backend.infrastructure.keys.KeyUnreadableException.Reason;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.OwnDatabase;
import com.reportix.aisolate.backend.support.RsaPairs;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
import java.util.function.BinaryOperator;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@SpringBootTest(classes = BackendApplication.class)
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
@TestPropertySource(properties = "aisolate.test.database=aisolate_person_keys")
class PersonKeyDirectoryIntegrationTest {

  /** A key service that is down: it still names its provider, and makes and opens nothing. */
  private static final KeyService DOWN =
      new KeyService() {
        @Override
        public String provider() {
          return "secret";
        }

        @Override
        public String masterKeyRef() {
          throw new KeyServiceUnavailableException("the key service is down", null);
        }

        @Override
        public CreatedKey createKeyPair(String subject, KeyPurpose purpose) {
          throw new KeyServiceUnavailableException("the key service is down", null);
        }

        @Override
        public CreatedKey createDataKey(String subject, KeyPurpose purpose) {
          throw new KeyServiceUnavailableException("the key service is down", null);
        }

        @Override
        public byte[] unwrap(
            String subject, KeyPurpose purpose, byte[] wrappedKey, String masterKeyRef) {
          throw new KeyServiceUnavailableException("the key service is down", null);
        }
      };

  /** How long a test of several callers waits for one of them before it fails. */
  private static final long PATIENCE_SECONDS = 60;

  @Autowired PersonKeyDirectory directory;
  @Autowired PersonKeyRepository repository;
  @Autowired KeyService keys;
  @Autowired JdbcClient db;
  @Autowired TransactionOperations transactions;

  private static String subject() {
    return "s-" + UUID.randomUUID();
  }

  private static String keyId() {
    return "pk_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
  }

  /** A row as SQL stores it, for what the directory itself never writes. */
  private record Row(Map<String, Object> columns) {

    /** A memory key's row that the table takes, under a key id and a subject of its own. */
    static Row valid() {
      Map<String, Object> columns = new LinkedHashMap<>();
      columns.put("key_id", keyId());
      columns.put("subject", subject());
      columns.put("purpose", "memory");
      columns.put("public_key", new byte[0]);
      columns.put("wrapped_key", new byte[] {1});
      columns.put("provider", "secret");
      columns.put("master_key_ref", BackendTestConfig.AUDIT_KEY_REF);
      return new Row(columns);
    }

    Row with(String column, Object value) {
      Map<String, Object> changed = new LinkedHashMap<>(columns);
      changed.put(column, value);
      return new Row(changed);
    }

    String text(String column) {
      return (String) columns.get(column);
    }
  }

  private void insert(Row row) {
    db.sql(
            "INSERT INTO person_keys ("
                + String.join(", ", row.columns().keySet())
                + ") VALUES ("
                + String.join(", ", Collections.nCopies(row.columns().size(), "?"))
                + ")")
        .params(new ArrayList<>(row.columns().values()))
        .update();
  }

  private long rowsOf(String subject) {
    return db.sql("SELECT count(*) FROM person_keys WHERE subject = ?")
        .param(subject)
        .query(Long.class)
        .single();
  }

  /**
   * The context's key service, which makes no key before as many callers as the barrier counts have
   * asked for one. A caller that waits there has found no row, so all of them create.
   */
  private KeyService meetingBeforeCreation(CyclicBarrier callers, AtomicInteger creations) {
    return new KeyService() {
      @Override
      public String provider() {
        return keys.provider();
      }

      @Override
      public String masterKeyRef() {
        return keys.masterKeyRef();
      }

      @Override
      public CreatedKey createKeyPair(String subject, KeyPurpose purpose) {
        meet();
        return keys.createKeyPair(subject, purpose);
      }

      @Override
      public CreatedKey createDataKey(String subject, KeyPurpose purpose) {
        meet();
        return keys.createDataKey(subject, purpose);
      }

      @Override
      public byte[] unwrap(
          String subject, KeyPurpose purpose, byte[] wrappedKey, String masterKeyRef) {
        return keys.unwrap(subject, purpose, wrappedKey, masterKeyRef);
      }

      private void meet() {
        creations.incrementAndGet();
        try {
          callers.await(PATIENCE_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException | BrokenBarrierException | TimeoutException e) {
          throw new IllegalStateException("not every caller reached the key service", e);
        }
      }
    };
  }

  /** A table that fails the test when it is asked: for what the directory refuses by itself. */
  private PersonKeyRepository neverAsked() {
    return new PersonKeyRepository(db) {
      @Override
      public Optional<PersonKey> find(String subject, KeyPurpose purpose) {
        throw new AssertionError("the table was asked");
      }

      @Override
      public void insertIfAbsent(
          String keyId, String subject, KeyPurpose purpose, CreatedKey created, String provider) {
        throw new AssertionError("the table was asked");
      }

      @Override
      public boolean deleteMemoryKey(String keyId) {
        throw new AssertionError("the table was asked");
      }
    };
  }

  /** A memory key's row as the table would answer it, for a subject the table was never asked. */
  private static PersonKey memoryKeyOf(String subject) {
    return new PersonKey(
        keyId(),
        subject,
        KeyPurpose.MEMORY,
        new byte[0],
        new byte[] {1},
        "secret",
        BackendTestConfig.AUDIT_KEY_REF,
        Instant.now());
  }

  @ParameterizedTest
  @EnumSource(KeyPurpose.class)
  void givenANewPerson_whenTheirKeyIsAsked_thenItIsCreatedAndStored(KeyPurpose purpose) {
    // Arrange
    String subject = subject();

    // Act
    PersonKey key = directory.getOrCreate(subject, purpose);

    // Assert
    assertThat(key.keyId()).matches("pk_[0-9a-f]{16}");
    assertThat(key.subject()).isEqualTo(subject);
    assertThat(key.purpose()).isEqualTo(purpose);
    assertThat(key.provider()).isEqualTo("secret");
    assertThat(key.masterKeyRef()).isEqualTo(BackendTestConfig.AUDIT_KEY_REF);
    assertThat(key.publicKey().length == 0).isEqualTo(purpose == KeyPurpose.MEMORY);
    assertThat(key.createdAt()).isNotNull();
    assertThat(directory.find(subject, purpose)).map(PersonKey::keyId).contains(key.keyId());
    // the purpose is stored by the name a wrapped key is bound to
    assertThat(
            db.sql("SELECT purpose FROM person_keys WHERE key_id = ?")
                .param(key.keyId())
                .query(String.class)
                .single())
        .isEqualTo(purpose.wire());
  }

  @ParameterizedTest
  @EnumSource(KeyPurpose.class)
  void givenAPersonWithAKey_whenAskedAgain_thenTheSameRow(KeyPurpose purpose) {
    // Arrange
    String subject = subject();
    PersonKey first = directory.getOrCreate(subject, purpose);

    // Act
    PersonKey second = directory.getOrCreate(subject, purpose);

    // Assert
    assertThat(second.keyId()).isEqualTo(first.keyId());
    assertThat(second.wrappedKey()).isEqualTo(first.wrappedKey());
  }

  @Test
  void givenOnePerson_whenBothPurposesAreAsked_thenTwoKeys() {
    // Arrange
    String subject = subject();

    // Act
    PersonKey audit = directory.getOrCreate(subject, KeyPurpose.AUDIT_TEXT);
    PersonKey memory = directory.getOrCreate(subject, KeyPurpose.MEMORY);

    // Assert
    assertThat(audit.keyId()).isNotEqualTo(memory.keyId());
    assertThat(rowsOf(subject)).isEqualTo(2);
  }

  @Test
  void givenAStoredKey_whenFoundByItsKeyId_thenItsRow() {
    // Arrange: two people's keys, so the row found is the one of that id
    PersonKey key = directory.getOrCreate(subject(), KeyPurpose.AUDIT_TEXT);
    directory.getOrCreate(subject(), KeyPurpose.AUDIT_TEXT);

    // Act
    Optional<PersonKey> found = directory.findByKeyId(key.keyId());

    // Assert
    assertThat(found).isPresent();
    assertThat(found.get().subject()).isEqualTo(key.subject());
    assertThat(found.get().purpose()).isEqualTo(KeyPurpose.AUDIT_TEXT);
    assertThat(found.get().wrappedKey()).isEqualTo(key.wrappedKey());
  }

  // A line names its key by an id of this form; anything else names no key. The null character
  // would be the driver's refusal, not an answer, were it sent to the table.
  @ParameterizedTest
  @ValueSource(
      strings = {"pk_00000000000000ff", "pk_1", "PK_00000000000000FF", "pk_00000000000000f\u0000"})
  void givenAKeyIdNoRowHas_whenFoundByIt_thenNone(String keyId) {
    // Arrange: the key ids in the table are pk_ and 16 random hex digits

    // Act
    Optional<PersonKey> found = directory.findByKeyId(keyId);

    // Assert
    assertThat(found).isEmpty();
  }

  @ParameterizedTest
  @EnumSource(KeyPurpose.class)
  void givenANewPerson_whenEightCallersAskAtOnce_thenOneRowAndTheSameKeyForAll(KeyPurpose purpose)
      throws Exception {
    // Arrange: eight callers released by one latch, as the replicas' first requests for a person
    // meet, and a key service that makes no key before all eight have asked it for one: each has
    // then found no row, and each goes on to store its own
    String subject = subject();
    AtomicInteger creations = new AtomicInteger();
    PersonKeyDirectory racing =
        new PersonKeyDirectory(repository, meetingBeforeCreation(new CyclicBarrier(8), creations));
    CountDownLatch go = new CountDownLatch(1);
    Callable<String> ask =
        () -> {
          go.await();
          return racing.getOrCreate(subject, purpose).keyId();
        };

    // Act: a caller that does not come back fails the test, at the barrier or here; none hangs it
    List<String> keyIds = new ArrayList<>();
    ExecutorService pool = Executors.newFixedThreadPool(8);
    try {
      List<Future<String>> answers = new ArrayList<>();
      for (int caller = 0; caller < 8; caller++) {
        answers.add(pool.submit(ask));
      }
      go.countDown();
      for (Future<String> answer : answers) {
        keyIds.add(answer.get(PATIENCE_SECONDS, TimeUnit.SECONDS));
      }
    } finally {
      pool.shutdownNow();
    }

    // Assert
    assertThat(creations).hasValue(8);
    assertThat(keyIds).hasSize(8);
    assertThat(keyIds.stream().distinct()).hasSize(1);
    assertThat(rowsOf(subject)).isEqualTo(1);
  }

  @Test
  void givenAStoredKey_whenUnwrapped_thenItIsTheKeyThatWasCreated() {
    // Arrange
    String subject = subject();
    PersonKey memory = directory.getOrCreate(subject, KeyPurpose.MEMORY);
    PersonKey audit = directory.getOrCreate(subject, KeyPurpose.AUDIT_TEXT);

    // Act: the second time from the row as the table answers it
    byte[] dataKey = directory.unwrap(memory);
    byte[] dataKeyAgain =
        directory.unwrap(directory.find(subject, KeyPurpose.MEMORY).orElseThrow());
    byte[] privateKey = directory.unwrap(audit);

    // Assert
    assertThat(dataKey).hasSize(32).isEqualTo(dataKeyAgain);
    assertThat(RsaPairs.match(audit.publicKey(), privateKey)).isTrue();
  }

  @ParameterizedTest
  @EnumSource(KeyPurpose.class)
  void givenARowMovedToAnotherPerson_whenUnwrapped_thenItDoesNotOpen(KeyPurpose purpose) {
    // Arrange: the first person's key, copied by SQL onto a row of another person
    PersonKey first = directory.getOrCreate(subject(), purpose);
    String other = subject();
    insert(
        Row.valid()
            .with("subject", other)
            .with("purpose", purpose.wire())
            .with("public_key", first.publicKey())
            .with("wrapped_key", first.wrappedKey()));
    PersonKey moved = directory.find(other, purpose).orElseThrow();

    // Act
    var unwrapped = assertThatThrownBy(() -> directory.unwrap(moved));

    // Assert
    unwrapped.isInstanceOfSatisfying(
        KeyUnreadableException.class, e -> assertThat(e.reason()).isEqualTo(Reason.DAMAGED));
  }

  @Test
  void givenARowWrappedUnderAnotherMasterKey_whenUnwrapped_thenKeyChangedAndTheRowStays() {
    // Arrange: under the master key in use these bytes do not open either, which alone would read
    // as damage
    Row row = Row.valid().with("wrapped_key", new byte[60]).with("master_key_ref", "00000000");
    insert(row);
    String subject = row.text("subject");
    PersonKey key = directory.find(subject, KeyPurpose.MEMORY).orElseThrow();

    // Act
    var unwrapped = assertThatThrownBy(() -> directory.unwrap(key));
    PersonKey askedAfterwards = directory.getOrCreate(subject, KeyPurpose.MEMORY);

    // Assert: no second key replaces the one that may open again under its own master key
    unwrapped.isInstanceOfSatisfying(
        KeyUnreadableException.class, e -> assertThat(e.reason()).isEqualTo(Reason.KEY_CHANGED));
    assertThat(askedAfterwards.keyId()).isEqualTo(row.text("key_id"));
    assertThat(rowsOf(subject)).isEqualTo(1);
  }

  @Test
  void givenARowOfAnotherProvider_whenUnwrapped_thenProviderChanged() {
    // Arrange: a wrapped key the provider in use would open, on a row that names another provider
    String subject = subject();
    CreatedKey created = keys.createDataKey(subject, KeyPurpose.MEMORY);
    Row row =
        Row.valid()
            .with("subject", subject)
            .with("wrapped_key", created.wrappedKey())
            .with("master_key_ref", created.masterKeyRef())
            .with("provider", "aws-kms");
    insert(row);
    PersonKey key = directory.find(subject, KeyPurpose.MEMORY).orElseThrow();

    // Act: the second time with a key service that answers nothing but that it is down
    var unwrapped = assertThatThrownBy(() -> directory.unwrap(key));
    var unwrappedWhileDown =
        assertThatThrownBy(() -> new PersonKeyDirectory(repository, DOWN).unwrap(key));
    PersonKey askedAfterwards = directory.getOrCreate(subject, KeyPurpose.MEMORY);

    // Assert: judged without the key service, and no second key replaces the one that its own
    // provider may open again
    unwrapped.isInstanceOfSatisfying(
        KeyUnreadableException.class,
        e -> assertThat(e.reason()).isEqualTo(Reason.PROVIDER_CHANGED));
    unwrappedWhileDown.isInstanceOfSatisfying(
        KeyUnreadableException.class,
        e -> assertThat(e.reason()).isEqualTo(Reason.PROVIDER_CHANGED));
    assertThat(askedAfterwards.keyId()).isEqualTo(row.text("key_id"));
    assertThat(rowsOf(subject)).isEqualTo(1);
  }

  @ParameterizedTest
  @EnumSource(KeyPurpose.class)
  void givenAKeyJustCreated_whenAskedWhetherItIsCurrent_thenItIs(KeyPurpose purpose) {
    // Arrange
    String subject = subject();
    PersonKey created = directory.getOrCreate(subject, purpose);

    // Act: the second time from the row as the table answers it
    boolean current = directory.isCurrent(created);
    boolean currentAsStored = directory.isCurrent(directory.find(subject, purpose).orElseThrow());

    // Assert
    assertThat(current).isTrue();
    assertThat(currentAsStored).isTrue();
  }

  @ParameterizedTest
  @MethodSource("rowsOfAnotherKeyService")
  void givenARowOfAnotherKeyService_whenAskedWhetherItIsCurrent_thenItIsNot(
      UnaryOperator<Row> another) {
    // Arrange: two rows as the key service in use writes them, one of them changed in one column
    Row own = Row.valid();
    Row changed = another.apply(Row.valid());
    insert(own);
    insert(changed);
    PersonKey ownKey = directory.find(own.text("subject"), KeyPurpose.MEMORY).orElseThrow();
    PersonKey changedKey = directory.find(changed.text("subject"), KeyPurpose.MEMORY).orElseThrow();

    // Act
    boolean ownIsCurrent = directory.isCurrent(ownKey);
    boolean changedIsCurrent = directory.isCurrent(changedKey);

    // Assert: it is the change alone that makes the row another key service's
    assertThat(ownIsCurrent).isTrue();
    assertThat(changedIsCurrent).isFalse();
  }

  static Stream<Arguments> rowsOfAnotherKeyService() {
    return Stream.of(
        arguments(
            named(
                "another master key's reference",
                (UnaryOperator<Row>) row -> row.with("master_key_ref", "00000000"))),
        arguments(
            named(
                "another provider", (UnaryOperator<Row>) row -> row.with("provider", "aws-kms"))));
  }

  @Test
  void
      givenTheKeyServiceIsDown_whenAskedWhetherAKeyIsCurrent_thenUnavailableForItsOwnProviderAlone() {
    // Arrange: a key service that cannot name its master key, and a row of each provider
    PersonKeyDirectory down = new PersonKeyDirectory(repository, DOWN);
    PersonKey own = directory.getOrCreate(subject(), KeyPurpose.MEMORY);
    Row row = Row.valid().with("provider", "aws-kms");
    insert(row);
    PersonKey anotherProviders =
        directory.find(row.text("subject"), KeyPurpose.MEMORY).orElseThrow();

    // Act
    var askedOfItsOwn = assertThatThrownBy(() -> down.isCurrent(own));
    boolean anotherProvidersIsCurrent = down.isCurrent(anotherProviders);

    // Assert: no answer rather than a wrong one, since the key may be current once the key service
    // is back; another provider's row is not current whatever the master key
    askedOfItsOwn.isInstanceOf(KeyServiceUnavailableException.class);
    assertThat(anotherProvidersIsCurrent).isFalse();
  }

  @Test
  void givenTheKeyServiceIsDown_whenAPersonWithAKeyAsks_thenTheyAreServed() {
    // Arrange
    String subject = subject();
    PersonKey created = directory.getOrCreate(subject, KeyPurpose.MEMORY);

    // Act
    PersonKey served =
        new PersonKeyDirectory(repository, DOWN).getOrCreate(subject, KeyPurpose.MEMORY);

    // Assert
    assertThat(served.keyId()).isEqualTo(created.keyId());
  }

  @ParameterizedTest
  @EnumSource(KeyPurpose.class)
  void givenTheKeyServiceIsDown_whenANewPersonAsks_thenUnavailableAndNothingIsStored(
      KeyPurpose purpose) {
    // Arrange
    String subject = subject();

    // Act
    var asked =
        assertThatThrownBy(
            () -> new PersonKeyDirectory(repository, DOWN).getOrCreate(subject, purpose));

    // Assert
    asked.isInstanceOf(KeyServiceUnavailableException.class);
    assertThat(directory.find(subject, purpose)).isEmpty();
  }

  @ParameterizedTest
  @MethodSource("subjectsNoKeyIsFor")
  void givenASubjectNoKeyIsFor_whenAKeyIsAsked_thenRefused(UnaryOperator<String> noKeyIsFor) {
    // Arrange: a table that must not be asked and the key service down, so the refusal is the
    // directory's own, before a key is made and before the database meets the subject
    String subject = noKeyIsFor.apply(subject());
    PersonKeyDirectory alone = new PersonKeyDirectory(neverAsked(), DOWN);

    // Act: a replacement as well, which is refused before its delete
    var found = assertThatThrownBy(() -> alone.find(subject, KeyPurpose.MEMORY));
    var asked = assertThatThrownBy(() -> alone.getOrCreate(subject, KeyPurpose.MEMORY));
    var replaced = assertThatThrownBy(() -> alone.replace(memoryKeyOf(subject)));

    // Assert
    found.isInstanceOf(IllegalArgumentException.class);
    asked.isInstanceOf(IllegalArgumentException.class);
    replaced.isInstanceOf(IllegalArgumentException.class);
  }

  @ParameterizedTest
  @MethodSource("longestSubjects")
  void givenASubjectOfTheLongestAKeyIsMadeFor_whenTheirKeyIsAsked_thenItIsStoredAndOpens(
      UnaryOperator<String> longest) {
    // Arrange
    String subject = longest.apply(subject());

    // Act
    PersonKey key = directory.getOrCreate(subject, KeyPurpose.MEMORY);
    byte[] dataKey = directory.unwrap(directory.find(subject, KeyPurpose.MEMORY).orElseThrow());

    // Assert: the key service and the table take the same longest subject
    assertThat(subject.getBytes(StandardCharsets.UTF_8)).hasSize(KeySubject.MAX_BYTES);
    assertThat(key.subject()).isEqualTo(subject);
    assertThat(dataKey).hasSize(32);
  }

  /** From a prefix of its own, in ASCII and of an even length, to a subject of 1,024 bytes. */
  static Stream<Arguments> longestSubjects() {
    UnaryOperator<String> inAsManyCharacters =
        unique -> unique + "s".repeat(KeySubject.MAX_BYTES - unique.length());
    UnaryOperator<String> inFewerCharacters =
        unique -> unique + "é".repeat((KeySubject.MAX_BYTES - unique.length()) / 2);
    return Stream.of(
        arguments(named("1,024 bytes in as many characters", inAsManyCharacters)),
        arguments(named("1,024 bytes in fewer characters", inFewerCharacters)));
  }

  @Test
  void
      givenASubjectThatIsNotWellFormedUnicode_whenAKeyIsAsked_thenRefusedAndNoOtherPersonsKeyIsAnswered() {
    // Arrange: an encoder that writes a lone surrogate as ? makes this subject another person's,
    // who has a key
    String unique = subject();
    directory.getOrCreate(unique + "?", KeyPurpose.MEMORY);
    String notWellFormed = unique + "\uD800";
    PersonKeyDirectory alone = new PersonKeyDirectory(neverAsked(), DOWN);

    // Act
    var found = assertThatThrownBy(() -> directory.find(notWellFormed, KeyPurpose.MEMORY));
    var asked = assertThatThrownBy(() -> directory.getOrCreate(notWellFormed, KeyPurpose.MEMORY));
    var foundAlone = assertThatThrownBy(() -> alone.find(notWellFormed, KeyPurpose.MEMORY));
    var askedAlone = assertThatThrownBy(() -> alone.getOrCreate(notWellFormed, KeyPurpose.MEMORY));

    // Assert: refused, and by the directory itself before its table is asked
    found.isInstanceOf(IllegalArgumentException.class);
    asked.isInstanceOf(IllegalArgumentException.class);
    foundAlone.isInstanceOf(IllegalArgumentException.class);
    askedAlone.isInstanceOf(IllegalArgumentException.class);
  }

  @ParameterizedTest
  @MethodSource("subjectsNoKeyIsFor")
  void givenASubjectNoKeyIsFor_whenTheTableIsAsked_thenRefused(UnaryOperator<String> noKeyIsFor) {
    // Arrange: the person whose row a lone surrogate written as ? would answer, and would keep
    // a key from being stored
    String unique = subject();
    directory.getOrCreate(unique + "?", KeyPurpose.MEMORY);
    String subject = noKeyIsFor.apply(unique);
    CreatedKey created =
        new CreatedKey(new byte[0], new byte[] {1}, BackendTestConfig.AUDIT_KEY_REF);

    // Act
    var found = assertThatThrownBy(() -> repository.find(subject, KeyPurpose.MEMORY));
    var inserted =
        assertThatThrownBy(() ->
            repository.insertIfAbsent(keyId(), subject, KeyPurpose.MEMORY, created, "secret"));

    // Assert
    found.isInstanceOf(IllegalArgumentException.class);
    inserted.isInstanceOf(IllegalArgumentException.class);
  }

  /**
   * From a prefix of its own to the subject: the lone surrogate needs the other person's. The last
   * three are what the table cannot hold: U+0000, and a subject one byte over the longest a key is
   * made for, the second time in fewer characters than that bound has bytes.
   */
  static Stream<Arguments> subjectsNoKeyIsFor() {
    return Stream.of(
        noKeyIsFor("not well-formed Unicode", unique -> unique + "\uD800"),
        noKeyIsFor("none", unique -> null),
        noKeyIsFor("empty", unique -> ""),
        noKeyIsFor("blank", unique -> "  "),
        noKeyIsFor("holding U+0000", unique -> unique + "\u0000"),
        noKeyIsFor("of 1,025 bytes", unique -> "s".repeat(KeySubject.MAX_BYTES + 1)),
        noKeyIsFor(
            "of 1,025 bytes in 513 characters",
            unique -> "é".repeat(KeySubject.MAX_BYTES / 2) + "s"));
  }

  private static Arguments noKeyIsFor(String name, UnaryOperator<String> subject) {
    return arguments(named(name, subject));
  }

  @Test
  void givenARowDeletedBetweenItsInsertAndItsRead_whenAKeyIsAsked_thenRefusedAndNotMadeAgain() {
    // Arrange: a table that loses every row as soon as it is stored
    String newPerson = subject();
    AtomicInteger inserts = new AtomicInteger();
    PersonKeyRepository losing =
        new PersonKeyRepository(db) {
          @Override
          public void insertIfAbsent(
              String keyId,
              String subject,
              KeyPurpose purpose,
              CreatedKey created,
              String provider) {
            inserts.incrementAndGet();
            super.insertIfAbsent(keyId, subject, purpose, created, provider);
            db.sql("DELETE FROM person_keys WHERE key_id = ?").param(keyId).update();
          }
        };

    // Act
    var asked =
        assertThatThrownBy(
            () -> new PersonKeyDirectory(losing, keys).getOrCreate(newPerson, KeyPurpose.MEMORY));

    // Assert
    asked.isInstanceOf(IllegalStateException.class);
    assertThat(inserts).hasValue(1);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void givenACallerInATransaction_whenAKeyIsAsked_thenRefusedAndNothingIsStored(boolean hasAKey) {
    // Arrange: refused whether or not the person has a key, so that a caller meets the refusal
    // at its first call and not at its first new person
    String subject = subject();
    if (hasAKey) {
      directory.getOrCreate(subject, KeyPurpose.MEMORY);
    }
    long stored = rowsOf(subject);

    // Act: inside a transaction, then the same call outside one
    var askedInside =
        assertThatThrownBy(() ->
            transactions.executeWithoutResult(
                tx -> directory.getOrCreate(subject, KeyPurpose.MEMORY)));
    long storedInside = rowsOf(subject);
    PersonKey askedOutside = directory.getOrCreate(subject, KeyPurpose.MEMORY);

    // Assert
    askedInside.isInstanceOf(IllegalStateException.class).hasMessageContaining("transaction");
    assertThat(storedInside).isEqualTo(stored);
    assertThat(askedOutside.subject()).isEqualTo(subject);
  }

  @Test
  void givenAListenerAfterACommit_whenAKeyIsAsked_thenRefusedAndNothingIsStored() {
    // Arrange: what runs after a commit still holds the transaction's connection, through the
    // second or the network call that making a key takes
    String subject = subject();
    AtomicReference<Throwable> asked = new AtomicReference<>();
    TransactionSynchronization afterCommit =
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            asked.set(catchThrowable(() -> directory.getOrCreate(subject, KeyPurpose.MEMORY)));
          }
        };

    // Act
    transactions.executeWithoutResult(
        tx -> TransactionSynchronizationManager.registerSynchronization(afterCommit));

    // Assert
    assertThat(asked.get())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("transaction");
    assertThat(rowsOf(subject)).isZero();
  }

  @Test
  void givenAnAuditKey_whenReplaceIsAsked_thenRefusedAndKept() {
    // Arrange: its private key alone opens the person's audit texts, and a new one would open none
    String subject = subject();
    PersonKey audit = directory.getOrCreate(subject, KeyPurpose.AUDIT_TEXT);

    // Act
    var replaced = assertThatThrownBy(() -> directory.replace(audit));

    // Assert
    replaced.isInstanceOf(IllegalArgumentException.class);
    assertThat(directory.find(subject, KeyPurpose.AUDIT_TEXT).orElseThrow())
        .usingRecursiveComparison()
        .isEqualTo(audit);
    assertThat(rowsOf(subject)).isEqualTo(1);
  }

  @ParameterizedTest
  @EnumSource(KeyPurpose.class)
  void givenAKeyOfEachPurpose_whenTheTableIsAskedToDeleteAMemoryKey_thenAMemoryKeyAloneGoes(
      KeyPurpose purpose) {
    // Arrange
    String subject = subject();
    PersonKey key = directory.getOrCreate(subject, purpose);

    // Act
    boolean deleted = repository.deleteMemoryKey(key.keyId());

    // Assert: the table's own guard, whatever its caller judged
    assertThat(deleted).isEqualTo(purpose == KeyPurpose.MEMORY);
    assertThat(directory.find(subject, purpose).isPresent())
        .isEqualTo(purpose != KeyPurpose.MEMORY);
  }

  @Test
  void givenAMemoryKeyReplaced_whenTheSameStaleKeyIsReplacedAgain_thenTheNewKeyStays() {
    // Arrange: two callers that met the same stale key, the second after the first replaced it;
    // conversations may already be sealed under the new key
    String subject = subject();
    PersonKey stale = directory.getOrCreate(subject, KeyPurpose.MEMORY);
    PersonKey first = directory.replace(stale);

    // Act
    PersonKey second = directory.replace(stale);

    // Assert
    assertThat(first.keyId()).isNotEqualTo(stale.keyId());
    assertThat(second.keyId()).isEqualTo(first.keyId());
    assertThat(directory.find(subject, KeyPurpose.MEMORY))
        .map(PersonKey::keyId)
        .contains(first.keyId());
    assertThat(rowsOf(subject)).isEqualTo(1);
  }

  @Test
  void givenACallerInATransaction_whenReplaceIsAsked_thenRefusedAndTheKeyStays() {
    // Arrange: a caller that goes on and commits, which would keep a delete made before the refusal
    // with no key in its place
    String subject = subject();
    PersonKey stale = directory.getOrCreate(subject, KeyPurpose.MEMORY);
    AtomicReference<Throwable> asked = new AtomicReference<>();

    // Act
    transactions.executeWithoutResult(
        tx -> asked.set(catchThrowable(() -> directory.replace(stale))));

    // Assert
    assertThat(asked.get())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("transaction");
    assertThat(directory.find(subject, KeyPurpose.MEMORY))
        .map(PersonKey::keyId)
        .contains(stale.keyId());
  }

  @Test
  void givenACallerInATransaction_whenAKeyIsFoundAndUnwrapped_thenAnswered() {
    // Arrange
    String subject = subject();
    PersonKey key = directory.getOrCreate(subject, KeyPurpose.MEMORY);

    // Act
    Optional<PersonKey> found =
        transactions.execute(tx -> directory.find(subject, KeyPurpose.MEMORY));
    byte[] unwrapped = transactions.execute(tx -> directory.unwrap(key));

    // Assert
    assertThat(found).map(PersonKey::keyId).contains(key.keyId());
    assertThat(unwrapped).hasSize(32);
  }

  @ParameterizedTest
  @MethodSource("changesTheTableRefuses")
  void givenARowThatBreaksTheTable_whenInserted_thenRefused(BinaryOperator<Row> change) {
    // Arrange: a person's stored key, and a second row that the table takes as it is
    Row stored = Row.valid();
    insert(stored);
    Row valid = Row.valid();
    Row broken = change.apply(valid, stored);

    // Act
    var inserted = assertThatThrownBy(() -> insert(broken));

    // Assert: it is the change alone that the table refuses
    inserted.isInstanceOf(DataAccessException.class);
    assertThatCode(() -> insert(valid)).doesNotThrowAnyException();
  }

  static Stream<Arguments> changesTheTableRefuses() {
    // a NULL passes every CHECK: only the column's NOT NULL refuses it
    Stream<Arguments> nulls =
        Stream.of(
                "subject",
                "purpose",
                "public_key",
                "wrapped_key",
                "provider",
                "master_key_ref",
                "created_at")
            .map(column -> change("NULL as " + column, (row, stored) -> row.with(column, null)));
    return Stream.concat(changesOfValue(), nulls);
  }

  private static Stream<Arguments> changesOfValue() {
    return Stream.of(
        change("a purpose the table does not know", (row, stored) -> row.with("purpose", "other")),
        change(
            "a memory key with a public key",
            (row, stored) -> row.with("public_key", new byte[] {1})),
        change(
            "an audit key without its public key",
            (row, stored) -> row.with("purpose", "audit-text")),
        change("a key id of another form", (row, stored) -> row.with("key_id", "pk_XYZ")),
        change("a provider the table does not know", (row, stored) -> row.with("provider", "hsm")),
        change("an empty wrapped key", (row, stored) -> row.with("wrapped_key", new byte[0])),
        change("an empty subject", (row, stored) -> row.with("subject", "")),
        change(
            "a subject of 1,025 bytes",
            (row, stored) -> row.with("subject", "s".repeat(KeySubject.MAX_BYTES + 1))),
        // counted in bytes, as the key service counts: this one has 513 characters
        change(
            "a subject of 1,025 bytes in fewer characters",
            (row, stored) -> row.with("subject", "é".repeat(KeySubject.MAX_BYTES / 2) + "s")),
        change("an empty master key reference", (row, stored) -> row.with("master_key_ref", "")),
        change(
            "a second key for a person's purpose",
            (row, stored) -> row.with("subject", stored.text("subject"))));
  }

  private static Arguments change(String name, BinaryOperator<Row> change) {
    return arguments(named(name, change));
  }
}
