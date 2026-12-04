package com.reportix.aisolate.backend.infrastructure.keys;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;

/**
 * The log levels the backend's application.properties pins under a root logger an operator sets to
 * DEBUG to diagnose KMS: the Apache client's wire log would write Decrypt's answer, a person's
 * private key, and its header log and the SDK's signer the session token.
 */
class HttpLogLevelsTest {

  @Configuration
  static class Nothing {}

  @Test
  void givenTheRootLoggerAtDebug_whenTheBackendStarts_thenNoWireHeaderOrSdkDebug() {
    // Arrange: a SpringApplication, not a context runner, since only it reads the backend's file
    // and sets the logging system up from it
    SpringApplication backend = new SpringApplication(Nothing.class);
    backend.setWebApplicationType(WebApplicationType.NONE);
    backend.setBannerMode(Banner.Mode.OFF);
    backend.setDefaultProperties(Map.<String, Object>of("logging.level.root", "debug"));

    // Act
    try (ConfigurableApplicationContext started = backend.run()) {

      // Assert: the root took, so the loggers below are quiet because of the file, not of the root
      assertThat(LoggerFactory.getLogger("com.reportix.aisolate.example").isDebugEnabled())
          .isTrue();
      assertThat(
              List.of(
                  "org.apache.http.wire",
                  "org.apache.http.headers",
                  "software.amazon.awssdk.request",
                  // logs the canonical request, whose signed headers hold the session token
                  "software.amazon.awssdk.http.auth.aws.internal.signer.DefaultV4RequestSigner"))
          .noneMatch(name -> LoggerFactory.getLogger(name).isDebugEnabled());
    } finally {
      // the test JVM is shared: every test after this one would log at DEBUG
      LoggingSystem.get(HttpLogLevelsTest.class.getClassLoader())
          .setLogLevel(LoggingSystem.ROOT_LOGGER_NAME, LogLevel.INFO);
    }
  }
}
