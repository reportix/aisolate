package com.reportix.aisolate.toolserver.infrastructure.policy;

import com.reportix.aisolate.config.ConfigurationLoader;
import com.reportix.aisolate.config.Lent;
import com.reportix.aisolate.toolserver.domain.LentSource;
import com.reportix.aisolate.toolserver.domain.PolicySource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Where the policies come from: the mounted documents, the same ConfigMap as the airlock pods, and
 * only their revision answers. And what the version lends: the lending directory's {@code
 * lent.json}, the same Secret as the airlock pod's.
 */
@Configuration
@Slf4j
public class PolicyConfig {

  /**
   * The file of the lending directory at each read, so that a lending the kubelet swaps in or out
   * holds at the next marked call. No directory, as in a local run, lends nothing.
   */
  @Bean
  LentSource lentSource(@Value("${aisolate.lending.dir:}") String lendingDir) {
    return () -> Lent.read(lendingDir);
  }

  @Bean
  PolicySource policySource(
      @Value("${aisolate.config.dir:}") String configDir,
      @Value("${aisolate.config.revision:}") String configRevision) {
    var configuration = ConfigurationLoader.load(configDir, configRevision);
    var source = new PolicySource(configuration);
    log.info(
        "config_loaded revision={} versions={}",
        configuration.revision(),
        source.listPolicies().stream()
            .map(policy -> policy.id() + "/" + policy.version())
            .toList());
    return source;
  }
}
