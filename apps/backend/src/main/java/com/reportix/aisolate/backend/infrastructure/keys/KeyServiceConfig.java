package com.reportix.aisolate.backend.infrastructure.keys;

import com.reportix.aisolate.backend.infrastructure.cluster.ClusterProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Chooses the key service the install runs with. */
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
}
