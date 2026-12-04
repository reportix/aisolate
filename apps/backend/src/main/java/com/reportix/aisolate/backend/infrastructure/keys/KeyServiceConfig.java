package com.reportix.aisolate.backend.infrastructure.keys;

import com.reportix.aisolate.backend.domain.audit.NewKeyLimiter;
import com.reportix.aisolate.backend.infrastructure.cluster.ClusterProperties;
import java.time.InstantSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Chooses the key service the install runs with, and bounds the new keys an airlock asks of it. */
@Configuration
class KeyServiceConfig {

  /**
   * The provider the settings name. Built at start, so a cluster without its master key stops
   * there, and not at the first person's key.
   */
  @Bean
  KeyService keyService(KeyServiceProperties properties, ClusterProperties cluster) {
    if (!SecretKeyService.PROVIDER.equals(properties.provider())) {
      // without the value: the master key's variable differs by a suffix, and a key set under this
      // one would reach the log
      throw new IllegalStateException(
          "AISOLATE_AUDIT_KEYS_PROVIDER must be \""
              + SecretKeyService.PROVIDER
              + "\": this backend builds no other key service (the value it holds is not shown)");
    }
    return new SecretKeyService(properties.masterKey(), cluster.enabled());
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
}
