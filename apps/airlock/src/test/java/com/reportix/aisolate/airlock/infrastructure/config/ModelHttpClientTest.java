package com.reportix.aisolate.airlock.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.http.client.autoconfigure.HttpClientAutoConfiguration;
import org.springframework.boot.http.client.autoconfigure.imperative.ImperativeHttpClientAutoConfiguration;
import org.springframework.boot.restclient.autoconfigure.RestClientAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.client.ReactorClientHttpRequestFactory;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestClient;

/**
 * The transport under Boot's {@link RestClient.Builder}, which {@code ChatConfig.llms} hands to the
 * Ollama and OpenAI clients: Reactor Netty, whatever HTTP client a dependency puts on the
 * classpath.
 */
class ModelHttpClientTest {

  /** The pod's own application.properties, with Boot's HTTP client and RestClient wiring. */
  private final ApplicationContextRunner context =
      new ApplicationContextRunner()
          .withInitializer(new ConfigDataApplicationContextInitializer())
          .withConfiguration(
              AutoConfigurations.of(
                  HttpClientAutoConfiguration.class,
                  ImperativeHttpClientAutoConfiguration.class,
                  RestClientAutoConfiguration.class));

  @Test
  void givenTheAirlocksProperties_whenTheModelsRestClientIsBuilt_thenItRunsOnReactorNetty() {
    // Arrange: the Bedrock module brings Apache HttpClient 5, which Boot's detection prefers

    // Act / Assert: the connection pool and the proxy handling the providers had before
    context.run(started -> {
      assertThat(started).hasNotFailed();
      RestClient.Builder http = started.getBean(RestClient.Builder.class);
      assertThat(ReflectionTestUtils.getField(http, "requestFactory"))
          .isInstanceOf(ReactorClientHttpRequestFactory.class);
    });
  }
}
