package com.reportix.aisolate.backend.infrastructure.keys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.reportix.aisolate.backend.infrastructure.cluster.ClusterProperties;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class KeyServiceConfigTest {

  private static final ClusterProperties NO_CLUSTER = new ClusterProperties(null);
  // the bytes 01 to 20
  private static final String ANOTHER_KEY = "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=";

  private final KeyServiceConfig config = new KeyServiceConfig();

  @Test
  void givenTheSecretProvider_whenBuilt_thenTheSecretKeyService() {
    // Arrange
    KeyServiceProperties properties =
        new KeyServiceProperties("secret", BackendTestConfig.AUDIT_KEY);

    // Act
    KeyService service = config.keyService(properties, NO_CLUSTER);
    String masterKeyRef =
        service.createDataKey(KeyServiceContractTest.SUBJECT, KeyPurpose.MEMORY).masterKeyRef();

    // Assert: the reference of the settings' master key, so it is the key the service wraps under
    assertThat(service.provider()).isEqualTo("secret");
    assertThat(masterKeyRef).isEqualTo(BackendTestConfig.AUDIT_KEY_REF);
  }

  @Test
  void givenTheSecretProviderWithATrailingNewline_whenBuilt_thenAccepted() {
    // Arrange: a value read from a file comes with one, and the refusal would not show it
    KeyServiceProperties properties =
        new KeyServiceProperties("secret\n", BackendTestConfig.AUDIT_KEY);

    // Act
    KeyService service = config.keyService(properties, NO_CLUSTER);

    // Assert
    assertThat(service.provider()).isEqualTo("secret");
  }

  @ParameterizedTest
  @ValueSource(strings = {"aws-kms", "hsm", "", "SECRET"})
  void givenAnotherProvider_whenBuilt_thenRefused(String provider) {
    // Arrange: a master key and no cluster, so nothing but the provider can refuse
    KeyServiceProperties properties =
        new KeyServiceProperties(provider, BackendTestConfig.AUDIT_KEY);

    // Act
    var built = assertThatThrownBy(() -> config.keyService(properties, NO_CLUSTER));

    // Assert: the refusal says it hides the value, or its reader would look for it
    built
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("AISOLATE_AUDIT_KEYS_PROVIDER")
        .hasMessageContaining("not shown");
  }

  @Test
  void givenTheMasterKeyAsTheProvider_whenBuilt_thenTheRefusalDoesNotCarryIt() {
    // Arrange: the two names differ by a suffix, so a key can be set under the wrong one
    KeyServiceProperties properties = new KeyServiceProperties(BackendTestConfig.AUDIT_KEY, "");

    // Act
    var built = assertThatThrownBy(() -> config.keyService(properties, NO_CLUSTER));

    // Assert
    built
        .isInstanceOf(IllegalStateException.class)
        .hasMessageNotContaining(BackendTestConfig.AUDIT_KEY);
  }

  @Test
  void givenAClusterAndNoMasterKey_whenBuilt_thenRefused() {
    // Arrange
    KeyServiceProperties properties = new KeyServiceProperties("secret", "");
    ClusterProperties cluster = new ClusterProperties("aisolate");

    // Act
    var built = assertThatThrownBy(() -> config.keyService(properties, cluster));

    // Assert: the provider's variable starts with the master key's name, and is not what refuses
    built
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("AISOLATE_AUDIT_KEY")
        .hasMessageNotContaining("AISOLATE_AUDIT_KEYS_PROVIDER");
  }

  @Test
  void givenNoClusterAndNoMasterKey_whenBuilt_thenNotRefused() {
    // Arrange: the laptop, which starts without a master key
    KeyServiceProperties properties = new KeyServiceProperties("secret", "");

    // Act
    KeyService service = config.keyService(properties, NO_CLUSTER);

    // Assert
    assertThat(service.provider()).isEqualTo("secret");
  }

  @Test
  void givenTheSettings_whenPrinted_thenWithoutTheMasterKey() {
    // Arrange
    KeyServiceProperties properties =
        new KeyServiceProperties("secret", BackendTestConfig.AUDIT_KEY);

    // Act
    String printed = properties.toString();

    // Assert
    assertThat(printed).contains("secret").doesNotContain(BackendTestConfig.AUDIT_KEY);
  }

  @Test
  void givenAMasterKeyAsTheProvider_whenPrinted_thenWithoutEitherValue() {
    // Arrange: a key set under the provider's name, beside the one under its own
    KeyServiceProperties properties =
        new KeyServiceProperties(BackendTestConfig.AUDIT_KEY, ANOTHER_KEY);

    // Act
    String printed = properties.toString();

    // Assert
    assertThat(printed).doesNotContain(BackendTestConfig.AUDIT_KEY, ANOTHER_KEY);
  }
}
