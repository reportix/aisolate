package com.reportix.aisolate.backend.infrastructure.keys;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The key service's settings ({@code aisolate.audit.keys.*}).
 *
 * @param provider the key service that wraps a person's keys: {@code secret}, the backend itself
 * @param masterKey the key the {@code secret} provider wraps them under: 32 random bytes,
 *     base64-encoded, required with a cluster namespace; blank: no key is made or opened
 * @param newPerMinute how many new keys one airlock may have made in any 60 seconds, over all its
 *     versions; below 1 the backend does not start
 */
@ConfigurationProperties("aisolate.audit.keys")
public record KeyServiceProperties(
    @DefaultValue(SecretKeyService.PROVIDER) String provider,
    String masterKey,
    @DefaultValue("60") int newPerMinute) {

  public KeyServiceProperties {
    // a value read from a file ends with a newline, and the refusal does not show the value: an
    // operator could not tell that one from the right value
    provider = provider == null ? null : provider.strip();
  }

  /**
   * Without the master key, and with the provider only when it is a known one: a key set under the
   * provider's variable must not reach a log line through this record either.
   */
  @Override
  public String toString() {
    String shown = SecretKeyService.PROVIDER.equals(provider) ? provider : "(not shown)";
    return "KeyServiceProperties[provider=" + shown + ", newPerMinute=" + newPerMinute + "]";
  }
}
