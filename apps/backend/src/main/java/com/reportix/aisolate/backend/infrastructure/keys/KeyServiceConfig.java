package com.reportix.aisolate.backend.infrastructure.keys;

import com.reportix.aisolate.backend.domain.audit.NewKeyLimiter;
import com.reportix.aisolate.backend.infrastructure.cluster.ClusterProperties;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.InstantSource;
import java.util.regex.Pattern;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.regions.Region;

/** Chooses the key service the install runs with, and bounds the new keys an airlock asks of it. */
@Configuration
class KeyServiceConfig {

  // the form of a Region's name, as a key ARN holds it: a value of another form is not shown
  private static final Pattern REGION = Pattern.compile("[a-z0-9-]+");

  /**
   * The provider the settings name. Built at start, so a cluster without its master key, or an
   * aws-kms key named in another form than its ARN, stops the backend there, and not at the first
   * person's key.
   */
  @Bean
  KeyService keyService(KeyServiceProperties properties, ClusterProperties cluster) {
    if (SecretKeyService.PROVIDER.equals(properties.provider())) {
      return new SecretKeyService(properties.masterKey(), cluster.enabled());
    }
    if (AwsKmsKeyService.PROVIDER.equals(properties.provider())) {
      return awsKms(properties.awsKms());
    }
    // without the value: the master key's variable differs by a suffix, and a key set under this
    // one would reach the log
    throw new IllegalStateException(
        "AISOLATE_AUDIT_KEYS_PROVIDER must be \""
            + SecretKeyService.PROVIDER
            + "\" or \""
            + AwsKmsKeyService.PROVIDER
            + "\": this backend builds no other key service (the value it holds is not shown)");
  }

  /**
   * How many new keys an airlock may have made in a minute. Built at start, so a limit that admits
   * no new person stops the backend there, and not every airlock at its first new person.
   */
  @Bean
  NewKeyLimiter newKeyLimiter(KeyServiceProperties properties) {
    if (properties.newPerMinute() < 1) {
      throw new IllegalStateException(
          "AISOLATE_AUDIT_KEYS_NEW_PER_MINUTE must be at least 1, and is "
              + properties.newPerMinute()
              + ": below 1 no person would get a first key, and every airlock would refuse them");
    }
    return new NewKeyLimiter(properties.newPerMinute(), InstantSource.system());
  }

  /**
   * The aws-kms service on the KMS key the settings name. Nothing here calls KMS, and the default
   * chain reads its credentials at the first call: an outage, or no way to the credentials, touches
   * a person's first exchange, a conversation whose memory key is no longer in memory and openings
   * alone, and not the start.
   */
  private static AwsKmsKeyService awsKms(KeyServiceProperties.AwsKms settings) {
    if (isBlank(settings.keyId())) {
      // unlike secret, aws-kms is never the default: chosen without its key it is a mistake, on the
      // laptop too
      throw new IllegalStateException(
          "AISOLATE_AUDIT_KEYS_AWS_KMS_KEY_ID must be set with the aws-kms provider: the ARN of the"
              + " KMS key that wraps every person's keys");
    }
    String keyRegion = AwsKmsKeyService.regionOf(settings.keyId());
    String region = settings.region();
    if (!isBlank(region) && !region.equals(keyRegion)) {
      // a Region is no secret, and naming both tells the operator which one to change; a value of
      // another form may be anything
      String named =
          REGION.matcher(region).matches()
              ? "names " + region
              : "names no Region (the value it holds is not shown)";
      throw new IllegalStateException(
          "AISOLATE_AUDIT_KEYS_AWS_KMS_REGION "
              + named
              + ", and the KMS key AISOLATE_AUDIT_KEYS_AWS_KMS_KEY_ID names is in "
              + keyRegion
              + ": a KMS key is used in its own Region (empty, the variable takes the key's)");
    }
    return new AwsKmsKeyService(
        AwsKmsKeyService.client(
            Region.of(keyRegion),
            endpoint(settings.endpoint()),
            DefaultCredentialsProvider.builder().build()),
        settings.keyId());
  }

  /** The endpoint the settings name; null for the Region's. */
  private static URI endpoint(String endpoint) {
    if (isBlank(endpoint)) {
      return null;
    }
    URI uri;
    try {
      uri = new URI(endpoint);
    } catch (URISyntaxException notAUrl) {
      uri = null;
    }
    if (uri == null
        || uri.getHost() == null
        || !("http".equalsIgnoreCase(uri.getScheme())
            || "https".equalsIgnoreCase(uri.getScheme()))) {
      // without the value, and without the parser's exception, which quotes it: a mistaken
      // setting may hold anything
      throw new IllegalStateException(
          "AISOLATE_AUDIT_KEYS_AWS_KMS_ENDPOINT must be an HTTP or HTTPS URL with a host, an"
              + " emulator's, or empty for the Region's, which a VPC endpoint with private DNS"
              + " answers for too (the value it holds is not shown)");
    }
    return uri;
  }

  private static boolean isBlank(String value) {
    return value == null || value.isBlank();
  }
}
