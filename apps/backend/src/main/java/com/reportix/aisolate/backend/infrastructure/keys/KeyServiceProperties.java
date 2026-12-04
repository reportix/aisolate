package com.reportix.aisolate.backend.infrastructure.keys;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The key service's settings ({@code aisolate.audit.keys.*}).
 *
 * @param provider the key service that wraps a person's keys: {@code secret}, the backend itself,
 *     or {@code aws-kms}, AWS KMS
 * @param masterKey the key the {@code secret} provider wraps them under: 32 random bytes,
 *     base64-encoded, required with a cluster namespace; blank: no key is made or opened
 * @param newPerMinute how many new keys one airlock may have made in any 60 seconds, over all its
 *     versions; below 1 the backend does not start
 * @param awsKms the {@code aws-kms} provider's settings
 */
@ConfigurationProperties("aisolate.audit.keys")
public record KeyServiceProperties(
    @DefaultValue(SecretKeyService.PROVIDER) String provider,
    String masterKey,
    @DefaultValue("60") int newPerMinute,
    @DefaultValue AwsKms awsKms) {

  public KeyServiceProperties {
    // a value read from a file ends with a newline, and the refusal does not show the value: an
    // operator could not tell that one from the right value
    provider = stripped(provider);
  }

  /**
   * Without the master key, and with the provider only when it is a known one: a key set under the
   * provider's variable must not reach a log line through this record either.
   */
  @Override
  public String toString() {
    String shown =
        SecretKeyService.PROVIDER.equals(provider) || AwsKmsKeyService.PROVIDER.equals(provider)
            ? provider
            : "(not shown)";
    return "KeyServiceProperties[provider=" + shown + ", newPerMinute=" + newPerMinute + "]";
  }

  /**
   * The aws-kms provider's settings, each stripped; blank: not set.
   *
   * @param keyId the ARN of the KMS key that wraps a person's keys, never an alias or a bare key
   *     id; required with aws-kms
   * @param region the KMS key's Region; blank: the one its ARN names
   * @param endpoint an HTTP or HTTPS URL to call in place of the Region's, an emulator's; blank:
   *     the Region's
   */
  public record AwsKms(String keyId, String region, String endpoint) {

    public AwsKms {
      // as the provider: the refusals do not show these values either
      keyId = stripped(keyId);
      region = stripped(region);
      endpoint = stripped(endpoint);
    }

    /**
     * Which are set, not their values: a mistaken one may hold anything, a credential too, and the
     * refusals do not show them.
     */
    @Override
    public String toString() {
      return "AwsKms[keyId="
          + set(keyId)
          + ", region="
          + set(region)
          + ", endpoint="
          + set(endpoint)
          + "]";
    }

    private static String set(String value) {
      return value == null || value.isEmpty() ? "(not set)" : "(set)";
    }
  }

  private static String stripped(String value) {
    return value == null ? null : value.strip();
  }
}
