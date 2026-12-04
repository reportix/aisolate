package com.reportix.aisolate.backend.domain.personkey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.infrastructure.keys.AwsKmsKeyService;
import com.reportix.aisolate.backend.infrastructure.keys.KeyPurpose;
import com.reportix.aisolate.backend.infrastructure.keys.KeyUnreadableException;
import com.reportix.aisolate.backend.infrastructure.keys.KeyUnreadableException.Reason;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.LocalKms;
import com.reportix.aisolate.backend.support.OwnDatabase;
import com.reportix.aisolate.backend.support.RsaPairs;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;

/**
 * The key directory on the aws-kms provider, with the table and a KMS API: what it stores of a key
 * KMS made, and how it reads a row of the secret provider. A database of its own, so that row is
 * the only one of another provider.
 */
// one KMS key for the class: a row an earlier test made under it is current, and the count of rows
// that are not is the secret one's alone
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@SpringBootTest(classes = BackendApplication.class)
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
@TestPropertySource(properties = "aisolate.test.database=aisolate_person_keys_kms")
class PersonKeyDirectoryAwsKmsIntegrationTest {

  @Autowired PersonKeyRepository repository;
  // the context's, on the secret provider
  @Autowired PersonKeyDirectory directory;

  private String keyArn;
  private PersonKeyDirectory kms;

  @BeforeAll
  void aDirectoryOnAKmsKey() {
    keyArn = LocalKms.newKey();
    // never closed: it shares the emulator's one client
    kms = new PersonKeyDirectory(repository, new AwsKmsKeyService(LocalKms.client(), keyArn));
  }

  private static String subject() {
    return "s-" + UUID.randomUUID();
  }

  @ParameterizedTest
  @EnumSource(KeyPurpose.class)
  void givenANewPerson_whenTheirKeyIsMadeThroughKms_thenTheRowNamesTheProviderAndTheKey(
      KeyPurpose purpose) {
    // Arrange
    String subject = subject();

    // Act: getOrCreate answers the row as the table holds it
    PersonKey key = kms.getOrCreate(subject, purpose);
    byte[] opened = kms.unwrap(key);
    boolean current = kms.isCurrent(key);

    // Assert
    assertThat(key.keyId()).matches("pk_[0-9a-f]{16}");
    assertThat(key.provider()).isEqualTo("aws-kms");
    assertThat(key.masterKeyRef()).isEqualTo(keyArn);
    assertThat(key.publicKey().length == 0).isEqualTo(purpose == KeyPurpose.MEMORY);
    switch (purpose) {
      case MEMORY -> assertThat(opened).hasSize(32);
      case AUDIT_TEXT -> assertThat(RsaPairs.match(key.publicKey(), opened)).isTrue();
    }
    assertThat(current).isTrue();
  }

  @Test
  void givenAKeyOfTheSecretProvider_whenTheKmsDirectoryReadsIt_thenProviderChangedAndNotCurrent() {
    // Arrange
    PersonKey secretKey = directory.getOrCreate(subject(), KeyPurpose.MEMORY);

    // Act
    var unwrapped = assertThatThrownBy(() -> kms.unwrap(secretKey));
    boolean current = kms.isCurrent(secretKey);
    long notCurrent = kms.countNotCurrent(KeyPurpose.MEMORY);

    // Assert
    unwrapped.isInstanceOfSatisfying(
        KeyUnreadableException.class,
        e -> assertThat(e.reason()).isEqualTo(Reason.PROVIDER_CHANGED));
    assertThat(current).isFalse();
    assertThat(notCurrent).isEqualTo(1);
  }
}
