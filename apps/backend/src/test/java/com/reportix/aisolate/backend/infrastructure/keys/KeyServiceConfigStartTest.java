package com.reportix.aisolate.backend.infrastructure.keys;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.backend.infrastructure.cluster.ClusterProperties;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

/**
 * The start, through the backend's own application.properties and the environment variables an
 * operator sets. KeyServiceConfigTest calls the bean's method, so it would pass with the master
 * key's variable mistyped in that file, or with a key service built only when first asked.
 */
class KeyServiceConfigStartTest {

  @Configuration
  @EnableConfigurationProperties({KeyServiceProperties.class, ClusterProperties.class})
  static class Settings {}

  /**
   * A backend of the key service alone, with these environment variables ({@code NAME=value}) in
   * place of the machine's: one exported in a developer's shell would make "no master key" untrue.
   * As environment variables and not as properties of the JVM, because Spring reads the two
   * differently: the provider's variable and the namespace's are named after their properties, so
   * Spring binds them by itself, whatever that file says, and the master key's arrives through its
   * line alone.
   */
  private static ApplicationContextRunner backend(String... variables) {
    String environment = StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;
    // split once: a key in base64 ends with = signs of its own
    Map<String, Object> given =
        Arrays.stream(variables)
            .map(variable -> variable.split("=", 2))
            .collect(Collectors.toMap(pair -> pair[0], pair -> pair[1]));
    return new ApplicationContextRunner()
        .withInitializer(context ->
            context
                .getEnvironment()
                .getPropertySources()
                .replace(environment, new SystemEnvironmentPropertySource(environment, given)))
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withUserConfiguration(KeyServiceConfig.class, Settings.class);
  }

  @Test
  void givenAClusterNamespaceAndNoMasterKey_whenStarted_thenRefused() {
    // Arrange
    ApplicationContextRunner backend = backend("AISOLATE_CLUSTER_NAMESPACE=aisolate");

    // Act / Assert: the provider's variable starts with the master key's name, and did not refuse
    backend.run(started ->
        assertThat(started)
            .getFailure()
            .rootCause()
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("AISOLATE_AUDIT_KEY")
            .hasMessageNotContaining("AISOLATE_AUDIT_KEYS_PROVIDER"));
  }

  @Test
  void givenAnotherProvider_whenStarted_thenRefused() {
    // Arrange: no cluster, so nothing but the provider can refuse
    ApplicationContextRunner backend = backend("AISOLATE_AUDIT_KEYS_PROVIDER=aws-kms");

    // Act / Assert
    backend.run(started ->
        assertThat(started)
            .getFailure()
            .rootCause()
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("AISOLATE_AUDIT_KEYS_PROVIDER"));
  }

  @Test
  void givenTheNewPerMinuteVariableBelowOne_whenStarted_thenRefused() {
    // Arrange: no cluster and the default provider, so nothing but the limit can refuse
    ApplicationContextRunner backend = backend("AISOLATE_AUDIT_KEYS_NEW_PER_MINUTE=0");

    // Act / Assert: at the start, and not when the first new person is refused
    backend.run(started ->
        assertThat(started)
            .getFailure()
            .rootCause()
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("AISOLATE_AUDIT_KEYS_NEW_PER_MINUTE"));
  }

  @Test
  void givenAClusterNamespaceAndTheMasterKey_whenStarted_thenTheSecretKeyServiceUnderIt() {
    // Arrange
    ApplicationContextRunner backend =
        backend(
            "AISOLATE_CLUSTER_NAMESPACE=aisolate",
            "AISOLATE_AUDIT_KEY=" + BackendTestConfig.AUDIT_KEY);

    // Act / Assert: the reference of the variable's key, so the variable reached the service
    backend.run(started -> {
      KeyService service = started.getBean(KeyService.class);
      assertThat(service.provider()).isEqualTo("secret");
      assertThat(
              service
                  .createDataKey(KeyServiceContractTest.SUBJECT, KeyPurpose.MEMORY)
                  .masterKeyRef())
          .isEqualTo(BackendTestConfig.AUDIT_KEY_REF);
    });
  }
}
