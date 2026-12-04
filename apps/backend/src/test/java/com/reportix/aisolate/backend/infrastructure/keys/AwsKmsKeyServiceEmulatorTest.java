package com.reportix.aisolate.backend.infrastructure.keys;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.backend.support.LocalKms;
import com.reportix.aisolate.backend.support.RsaPairs;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import software.amazon.awssdk.core.SdkBytes;

/**
 * The key service contract against a KMS API: local-kms in a container. The services share the
 * emulator's one client, so none of them is closed.
 */
class AwsKmsKeyServiceEmulatorTest extends KeyServiceContractTest {

  private final String keyArn = LocalKms.newKey();
  private final KeyService onKey = new AwsKmsKeyService(LocalKms.client(), keyArn);
  private final KeyService onAnotherKey =
      new AwsKmsKeyService(LocalKms.client(), LocalKms.newKey());
  private final KeyService withoutAKey = new AwsKmsKeyService(LocalKms.client(), "");

  @Override
  protected KeyService service() {
    return onKey;
  }

  @Override
  protected KeyService serviceOnAnotherMasterKey() {
    return onAnotherKey;
  }

  @Override
  protected KeyService serviceWithoutAMasterKey() {
    return withoutAKey;
  }

  /**
   * Past local-kms's header: one byte, the key ARN's length, the key ARN, and 4 bytes, the version
   * of the key that sealed it. Given the KeyId, local-kms reads the ARN there and does not
   * authenticate it, so a flipped byte in it still opens; KMS answers IncorrectKeyException. That
   * is the emulator's leniency, not the provider's, and the test of the header below pins it.
   */
  @Override
  protected int authenticatedFrom(byte[] wrappedKey) {
    return 1 + Byte.toUnsignedInt(wrappedKey[0]) + 4;
  }

  /**
   * The context written out, not through the provider's constants: these are the names a key
   * policy's conditions and a grant's constraint name, so a change to them must fail here.
   */
  @ParameterizedTest
  @EnumSource(KeyPurpose.class)
  void givenAWrappedKey_whenKmsDecryptsItWithTheContextByName_thenItOpens(KeyPurpose purpose) {
    // Arrange
    CreatedKey created = created(purpose);
    Map<String, String> context =
        Map.of("aisolate:subject", SUBJECT, "aisolate:purpose", purpose.wire());

    // Act
    byte[] opened =
        LocalKms.client()
            .decrypt(request ->
                request
                    .keyId(keyArn)
                    .ciphertextBlob(SdkBytes.fromByteArray(created.wrappedKey()))
                    .encryptionContext(context))
            .plaintext()
            .asByteArray();

    // Assert
    switch (purpose) {
      case MEMORY -> assertThat(opened).hasSize(32);
      case AUDIT_TEXT -> assertThat(RsaPairs.match(created.publicKey(), opened)).isTrue();
    }
  }

  @Test
  void givenAKeyMadeOnTheEmulator_whenItsReferenceIsRead_thenTheKeyArn() {
    // Arrange
    KeyService service = service();

    // Act
    String masterKeyRef = service.masterKeyRef();

    // Assert: in the Region and account the emulator was given, so it reads as a key ARN does
    assertThat(masterKeyRef)
        .isEqualTo(keyArn)
        .matches("^arn:aws:kms:eu-west-2:111122223333:key/[0-9a-f-]{36}$");
  }

  /**
   * When this fails, local-kms authenticates its header, and the override of {@link
   * #authenticatedFrom} goes: the contract's flipped-byte tests then flip the header as well.
   */
  @Test
  void givenTheEmulatorsHeader_whenAByteOfItsKeyArnIsFlipped_thenTheEmulatorStillOpensIt() {
    // Arrange: byte 40 is the key id's first character, after the length and
    // arn:aws:kms:eu-west-2:111122223333:key/
    byte[] wrapped = dataKey.wrappedKey();
    byte[] flipped = wrapped.clone();
    flipped[40] ^= 1;

    // Act
    byte[] key = service().unwrap(SUBJECT, KeyPurpose.MEMORY, flipped, dataKey.masterKeyRef());

    // Assert: the header is the one the flip was aimed at
    assertThat(new String(wrapped, 1, Byte.toUnsignedInt(wrapped[0]), StandardCharsets.US_ASCII))
        .isEqualTo(keyArn);
    assertThat(key).hasSize(32);
  }
}
