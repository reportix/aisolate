package com.reportix.aisolate.backend.infrastructure.keys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.reportix.aisolate.backend.domain.audit.NewKeyLimiter;
import com.reportix.aisolate.backend.infrastructure.cluster.ClusterProperties;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.kms.KmsServiceClientConfiguration;

class KeyServiceConfigTest {

  private static final ClusterProperties NO_CLUSTER = new ClusterProperties(null);
  private static final KeyServiceProperties.AwsKms NO_AWS_KMS =
      new KeyServiceProperties.AwsKms(null, null, null);
  // the bytes 01 to 20
  private static final String ANOTHER_KEY = "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=";
  private static final String ARN =
      "arn:aws:kms:eu-west-2:111122223333:key/1234abcd-12ab-34cd-56ef-1234567890ab";
  // nothing listens there, so a test that called KMS would fail
  private static final String ENDPOINT = "http://127.0.0.1:9";
  // AWS's documentation's example of a secret access key: a credential set under the wrong name
  private static final String CREDENTIAL = "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY";

  private final KeyServiceConfig config = new KeyServiceConfig();
  // each aws-kms service owns an HTTP client
  private final List<KeyService> services = new ArrayList<>();

  @AfterEach
  void closeTheClients() {
    services.stream()
        .filter(AwsKmsKeyService.class::isInstance)
        .map(AwsKmsKeyService.class::cast)
        .forEach(AwsKmsKeyService::close);
  }

  @Test
  void givenTheSecretProvider_whenBuilt_thenTheSecretKeyService() {
    // Arrange
    KeyServiceProperties properties =
        new KeyServiceProperties("secret", BackendTestConfig.AUDIT_KEY, 60, NO_AWS_KMS);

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
        new KeyServiceProperties("secret\n", BackendTestConfig.AUDIT_KEY, 60, NO_AWS_KMS);

    // Act
    KeyService service = config.keyService(properties, NO_CLUSTER);

    // Assert
    assertThat(service.provider()).isEqualTo("secret");
  }

  @ParameterizedTest
  @ValueSource(strings = {"hsm", "", "SECRET", "AWS-KMS", "aws_kms"})
  void givenAnotherProvider_whenBuilt_thenRefused(String provider) {
    // Arrange: a master key and no cluster, so nothing but the provider can refuse
    KeyServiceProperties properties =
        new KeyServiceProperties(provider, BackendTestConfig.AUDIT_KEY, 60, NO_AWS_KMS);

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
    KeyServiceProperties properties =
        new KeyServiceProperties(BackendTestConfig.AUDIT_KEY, "", 60, NO_AWS_KMS);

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
    KeyServiceProperties properties = new KeyServiceProperties("secret", "", 60, NO_AWS_KMS);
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
    KeyServiceProperties properties = new KeyServiceProperties("secret", "", 60, NO_AWS_KMS);

    // Act
    KeyService service = config.keyService(properties, NO_CLUSTER);

    // Assert
    assertThat(service.provider()).isEqualTo("secret");
  }

  @ParameterizedTest
  @ValueSource(ints = {0, -1})
  void givenNewPerMinuteBelowOne_whenStarted_thenRefused(int newPerMinute) {
    // Arrange: the provider and its master key as a backend starts with, so nothing but the limit
    // can refuse
    KeyServiceProperties properties =
        new KeyServiceProperties("secret", BackendTestConfig.AUDIT_KEY, newPerMinute, NO_AWS_KMS);

    // Act
    var built = assertThatThrownBy(() -> config.newKeyLimiter(properties));

    // Assert
    built
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("AISOLATE_AUDIT_KEYS_NEW_PER_MINUTE");
  }

  @Test
  void givenNewPerMinuteOfOne_whenBuilt_thenALimiterOfOneNewKeyAMinute() {
    // Arrange: the lowest limit a backend starts with
    KeyServiceProperties properties =
        new KeyServiceProperties("secret", BackendTestConfig.AUDIT_KEY, 1, NO_AWS_KMS);

    // Act
    NewKeyLimiter limiter = config.newKeyLimiter(properties);
    boolean first = limiter.tryAcquire("hr-acme/acme-hr");
    boolean second = limiter.tryAcquire("hr-acme/acme-hr");

    // Assert
    assertThat(first).isTrue();
    assertThat(second).isFalse();
  }

  @Test
  void givenTheSettings_whenPrinted_thenWithoutTheMasterKey() {
    // Arrange
    KeyServiceProperties properties =
        new KeyServiceProperties("secret", BackendTestConfig.AUDIT_KEY, 60, NO_AWS_KMS);

    // Act
    String printed = properties.toString();

    // Assert
    assertThat(printed.contains(BackendTestConfig.AUDIT_KEY)).as("the audit key printed").isFalse();
    assertThat(printed).contains("secret");
  }

  @Test
  void givenAMasterKeyAsTheProvider_whenPrinted_thenWithoutEitherValue() {
    // Arrange: a key set under the provider's name, beside the one under its own
    KeyServiceProperties properties =
        new KeyServiceProperties(BackendTestConfig.AUDIT_KEY, ANOTHER_KEY, 60, NO_AWS_KMS);

    // Act
    String printed = properties.toString();

    // Assert
    assertThat(printed.contains(BackendTestConfig.AUDIT_KEY)).as("the audit key printed").isFalse();
    assertThat(printed.contains(ANOTHER_KEY)).as("the other key printed").isFalse();
  }

  @Test
  void givenTheAwsKmsProvider_whenBuilt_thenTheKmsKeyServiceOnTheKeyArn() {
    // Arrange: no Region of its own, so the key ARN's
    KeyServiceProperties properties = awsKms(ARN, "", ENDPOINT);

    // Act
    KeyService service = build(properties, NO_CLUSTER);

    // Assert
    assertThat(service).isInstanceOf(AwsKmsKeyService.class);
    KmsServiceClientConfiguration client =
        ((AwsKmsKeyService) service).kms().serviceClientConfiguration();
    assertThat(service.provider()).isEqualTo("aws-kms");
    assertThat(service.masterKeyRef()).isEqualTo(ARN);
    assertThat(client.region()).isEqualTo(Region.EU_WEST_2);
    assertThat(client.endpointOverride()).contains(URI.create(ENDPOINT));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = "aisolate")
  void givenAwsKmsWithoutAKeyId_whenBuilt_thenRefused(String namespace) {
    // Arrange: aws-kms is never the default, so chosen without its key it is a mistake, on the
    // laptop too
    KeyServiceProperties properties = awsKms("", "", "");
    ClusterProperties cluster = new ClusterProperties(namespace);

    // Act
    var built = assertThatThrownBy(() -> build(properties, cluster));

    // Assert
    built
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("AISOLATE_AUDIT_KEYS_AWS_KMS_KEY_ID");
  }

  @Test
  void givenAwsKmsAndAnAlias_whenBuilt_thenRefused() {
    // Arrange: an alias can be moved to another key, after which no stored key would name the one
    // that wrapped it
    KeyServiceProperties properties = awsKms("alias/aisolate", "", "");

    // Act
    var built = assertThatThrownBy(() -> build(properties, NO_CLUSTER));

    // Assert
    built
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("AISOLATE_AUDIT_KEYS_AWS_KMS_KEY_ID")
        .hasMessageNotContaining("alias/aisolate");
  }

  @Test
  void givenARegionOtherThanTheKeys_whenBuilt_thenRefused() {
    // Arrange: a KMS key is used in its own Region
    KeyServiceProperties properties = awsKms(ARN, "eu-central-1", "");

    // Act
    var built = assertThatThrownBy(() -> build(properties, NO_CLUSTER));

    // Assert: both Regions, which are not secret, so the operator sees which one to change
    built
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("AISOLATE_AUDIT_KEYS_AWS_KMS_REGION")
        .hasMessageContaining("eu-central-1")
        .hasMessageContaining("eu-west-2");
  }

  @Test
  void givenACredentialAsTheRegion_whenBuilt_thenRefusedWithoutIt() {
    // Arrange: a value that has not the form of a Region's name may be anything
    KeyServiceProperties properties = awsKms(ARN, CREDENTIAL, "");

    // Act
    var built = assertThatThrownBy(() -> build(properties, NO_CLUSTER));

    // Assert
    built
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("AISOLATE_AUDIT_KEYS_AWS_KMS_REGION")
        .hasMessageContaining("not shown")
        .hasMessageNotContaining(CREDENTIAL);
  }

  @Test
  void givenTheKeysRegion_whenBuilt_thenAccepted() {
    // Arrange: no endpoint, so the Region's
    KeyServiceProperties properties = awsKms(ARN, "eu-west-2", "");

    // Act
    KeyService service = build(properties, NO_CLUSTER);

    // Assert
    KmsServiceClientConfiguration client =
        ((AwsKmsKeyService) service).kms().serviceClientConfiguration();
    assertThat(service.masterKeyRef()).isEqualTo(ARN);
    assertThat(client.region()).isEqualTo(Region.EU_WEST_2);
    assertThat(client.endpointOverride()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"localhost:4566", "ftp://kms.example", "http://"})
  void givenAnEndpointThatIsNoHttpUrl_whenBuilt_thenRefused(String endpoint) {
    // Arrange
    KeyServiceProperties properties = awsKms(ARN, "", endpoint);

    // Act
    var built = assertThatThrownBy(() -> build(properties, NO_CLUSTER));

    // Assert
    built
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("AISOLATE_AUDIT_KEYS_AWS_KMS_ENDPOINT")
        .hasMessageNotContaining(endpoint);
  }

  @Test
  void givenAwsKmsSettingsEndingInANewline_whenBuilt_thenAccepted() {
    // Arrange: a value read from a file comes with one, and the refusals would not show it
    KeyServiceProperties properties = awsKms(ARN + "\n", "eu-west-2\n", ENDPOINT + "\n");

    // Act
    KeyService service = build(properties, NO_CLUSTER);

    // Assert
    KmsServiceClientConfiguration client =
        ((AwsKmsKeyService) service).kms().serviceClientConfiguration();
    assertThat(service.masterKeyRef()).isEqualTo(ARN);
    assertThat(client.region()).isEqualTo(Region.EU_WEST_2);
    assertThat(client.endpointOverride()).contains(URI.create(ENDPOINT));
  }

  @Test
  void givenAwsKmsInAClusterWithoutAMasterKey_whenBuilt_thenNotRefused() {
    // Arrange: the master key is the secret provider's alone
    KeyServiceProperties properties = awsKms(ARN, "", ENDPOINT);
    ClusterProperties cluster = new ClusterProperties("aisolate");

    // Act
    KeyService service = build(properties, cluster);

    // Assert
    assertThat(service.provider()).isEqualTo("aws-kms");
  }

  @Test
  void givenTheAwsKmsProvider_whenPrinted_thenItIsShown() {
    // Arrange: a master key set beside it all the same
    KeyServiceProperties properties =
        new KeyServiceProperties(
            "aws-kms",
            BackendTestConfig.AUDIT_KEY,
            60,
            new KeyServiceProperties.AwsKms(ARN, "", ENDPOINT));

    // Act
    String printed = properties.toString();

    // Assert
    assertThat(printed.contains(BackendTestConfig.AUDIT_KEY)).as("the audit key printed").isFalse();
    assertThat(printed).contains("aws-kms");
  }

  @Test
  void givenACredentialAsTheKeyId_whenTheAwsKmsSettingsArePrinted_thenWithoutTheirValues() {
    // Arrange: the refusals do not show the key id or the endpoint, so neither may this
    KeyServiceProperties.AwsKms settings =
        new KeyServiceProperties.AwsKms(CREDENTIAL, "eu-west-2", ENDPOINT);

    // Act
    String printed = settings.toString();

    // Assert
    assertThat(printed.contains(CREDENTIAL)).as("the credential printed").isFalse();
    assertThat(printed.contains(ENDPOINT)).as("the endpoint printed").isFalse();
  }

  /** The aws-kms provider with these settings, and no master key, which it does not use. */
  private static KeyServiceProperties awsKms(String keyId, String region, String endpoint) {
    return new KeyServiceProperties(
        "aws-kms", "", 60, new KeyServiceProperties.AwsKms(keyId, region, endpoint));
  }

  private KeyService build(KeyServiceProperties properties, ClusterProperties cluster) {
    KeyService service = config.keyService(properties, cluster);
    services.add(service);
    return service;
  }
}
