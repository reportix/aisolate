package com.reportix.aisolate.airlock.infrastructure.gateway;

import com.reportix.aisolate.airlock.domain.airlock.AirlockCatalog;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.domain.chat.audit.GatewayLine;
import com.reportix.aisolate.airlock.domain.gateway.GatewayService;
import com.reportix.aisolate.airlock.domain.gateway.ModelRoute;
import com.reportix.aisolate.airlock.infrastructure.config.AirlockProperties;
import com.reportix.aisolate.airlock.infrastructure.config.BedrockClient;
import com.reportix.aisolate.airlock.infrastructure.config.ChatConfig;
import com.reportix.aisolate.airlock.infrastructure.config.LlmCatalog;
import com.reportix.aisolate.config.AirlockVersionDocument;
import io.micrometer.observation.ObservationRegistry;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import tools.jackson.databind.json.JsonMapper;

/**
 * Wires a gateway's call: one route per model of the gateway this pod serves, by its provider, with
 * the catalogue's entry the controller rendered for it; the model read timeout as the chat side
 * reads it; the deadline from {@code aisolate.exchange.max-duration}.
 */
@Configuration
public class GatewayConfig {

  @Bean
  GatewayService gatewayService(
      AirlockCatalog airlocks,
      Environment env,
      AirlockProperties properties,
      AuditLog auditLog,
      ExchangeTracing tracing,
      JsonMapper jsonMapper,
      ObjectProvider<ObservationRegistry> observations) {
    long maxAnswerBytes = properties.gateway().maxAnswerBytes();
    Duration readTimeout = ChatConfig.modelReadTimeout(env);
    Map<String, GatewayService.Route> routes =
        properties.config().discoveryOnly()
            ? Map.of()
            : routes(
                airlocks.served(),
                env::getProperty,
                new ModelObservation(observations.getIfAvailable(() -> ObservationRegistry.NOOP)),
                maxAnswerBytes,
                readTimeout);
    return new GatewayService(
        routes,
        auditLog,
        tracing,
        jsonMapper,
        properties.audit().failClosed(),
        maxAnswerBytes,
        properties.exchange().maxDuration(),
        readTimeout);
  }

  /**
   * By the gateway's model id. A pod whose one version is a gateway has each of its models in its
   * catalogue, or it did not start (ChatConfig); a pod serving more than that one may lack some,
   * which then have no route.
   */
  private static Map<String, GatewayService.Route> routes(
      List<AirlockDefinition> served,
      UnaryOperator<String> env,
      ModelObservation spans,
      long maxAnswerBytes,
      Duration readTimeout) {
    Set<String> models =
        served.stream()
            .map(AirlockDefinition::gateway)
            .filter(Objects::nonNull)
            .flatMap(gateway -> gateway.models().stream())
            .collect(Collectors.toSet());
    if (models.isEmpty()) {
      return Map.of();
    }
    // HTTP/1.1: over plain http the JDK client would otherwise ask each request to upgrade to h2c,
    // headers of its own beside the route's
    HttpClient.Builder client =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5));
    ProxySelector proxies = ProxySelector.getDefault();
    if (proxies != null) {
      client.proxy(proxies);
    }
    HttpClient http = client.build();
    Map<String, GatewayService.Route> routes = new HashMap<>();
    for (LlmCatalog.Entry entry : LlmCatalog.read(env, false).entries()) {
      if (models.contains(entry.id())) {
        routes.put(
            entry.id(),
            new GatewayService.Route(
                new GatewayLine.Model(entry.id(), entry.model(), entry.provider()),
                route(entry, http, spans, maxAnswerBytes, readTimeout)));
      }
    }
    return routes;
  }

  /**
   * {@code <url>/chat/completions} for OpenAI's API, whose URL holds its version; Ollama's own; a
   * Bedrock model's clients at its URL, signing for the Region it names with the catalogue's keys.
   */
  private static ModelRoute route(
      LlmCatalog.Entry entry,
      HttpClient http,
      ModelObservation spans,
      long maxAnswerBytes,
      Duration readTimeout) {
    String url = entry.url().replaceAll("/+$", "");
    return switch (entry.provider()) {
      case AirlockVersionDocument.OPENAI ->
          new OpenAiForward(entry, url + "/chat/completions", http, spans, maxAnswerBytes);
      case AirlockVersionDocument.OLLAMA ->
          new OpenAiForward(entry, url + "/v1/chat/completions", http, spans, maxAnswerBytes);
      case AirlockVersionDocument.BEDROCK -> {
        URI endpoint = URI.create(entry.url());
        Region region = Region.of(entry.region());
        AwsCredentialsProvider keys =
            StaticCredentialsProvider.create(
                AwsBasicCredentials.create(entry.accessKeyId(), entry.secretAccessKey()));
        ProxySelector proxies = ProxySelector.getDefault();
        yield new BedrockRoute(
            entry,
            BedrockClient.runtime(endpoint, region, keys, readTimeout, proxies),
            BedrockClient.runtimeAsync(endpoint, region, keys, readTimeout, proxies),
            spans);
      }
      default -> throw new IllegalStateException("no route for the provider " + entry.provider());
    };
  }
}
