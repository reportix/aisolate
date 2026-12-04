package com.reportix.aisolate.airlock.infrastructure.gateway;

import com.reportix.aisolate.airlock.domain.airlock.AirlockCatalog;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.domain.chat.audit.GatewayLine;
import com.reportix.aisolate.airlock.domain.gateway.AnswerRelay;
import com.reportix.aisolate.airlock.domain.gateway.Ending;
import com.reportix.aisolate.airlock.domain.gateway.GatewayService;
import com.reportix.aisolate.airlock.domain.gateway.ModelRoute;
import com.reportix.aisolate.airlock.infrastructure.config.AirlockProperties;
import com.reportix.aisolate.airlock.infrastructure.config.ChatConfig;
import com.reportix.aisolate.airlock.infrastructure.config.LlmCatalog;
import com.reportix.aisolate.config.AirlockVersionDocument;
import io.micrometer.observation.ObservationRegistry;
import java.net.ProxySelector;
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
import tools.jackson.databind.json.JsonMapper;

/**
 * Wires a gateway's call: one route per model of the gateway this pod serves, by its provider, with
 * the catalogue's entry the controller rendered for it; the model read timeout as the chat side
 * reads it; the deadline from {@code aisolate.exchange.max-duration}.
 */
@Configuration
public class GatewayConfig {

  /** A Bedrock model's route until the gateway translates to Converse: OpenAI's 501. */
  private static final ModelRoute BEDROCK_NOT_YET =
      (call, relay) -> {
        relay.reject(
            501,
            AnswerRelay.error(
                "this gateway does not reach Bedrock models yet",
                "server_error",
                null,
                "not_implemented"));
        return new Ending(GatewayLine.Outcome.UPSTREAM_ERROR, 501);
      };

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
    Map<String, GatewayService.Route> routes =
        properties.config().discoveryOnly()
            ? Map.of()
            : routes(
                airlocks.served(),
                env::getProperty,
                new ModelObservation(observations.getIfAvailable(() -> ObservationRegistry.NOOP)),
                maxAnswerBytes);
    return new GatewayService(
        routes,
        auditLog,
        tracing,
        jsonMapper,
        properties.audit().failClosed(),
        maxAnswerBytes,
        properties.exchange().maxDuration(),
        ChatConfig.modelReadTimeout(env));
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
      long maxAnswerBytes) {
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
                route(entry, http, spans, maxAnswerBytes)));
      }
    }
    return routes;
  }

  /** {@code <url>/chat/completions} for OpenAI's API, whose URL holds its version; Ollama's own. */
  private static ModelRoute route(
      LlmCatalog.Entry entry, HttpClient http, ModelObservation spans, long maxAnswerBytes) {
    String url = entry.url().replaceAll("/+$", "");
    return switch (entry.provider()) {
      case AirlockVersionDocument.OPENAI ->
          new OpenAiForward(entry, url + "/chat/completions", http, spans, maxAnswerBytes);
      case AirlockVersionDocument.OLLAMA ->
          new OpenAiForward(entry, url + "/v1/chat/completions", http, spans, maxAnswerBytes);
      default -> BEDROCK_NOT_YET;
    };
  }
}
