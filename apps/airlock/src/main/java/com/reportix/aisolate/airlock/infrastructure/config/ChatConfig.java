package com.reportix.aisolate.airlock.infrastructure.config;

import com.reportix.aisolate.airlock.domain.airlock.AirlockCatalog;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.AgentLoopService;
import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.chat.HandlerCatalog;
import com.reportix.aisolate.airlock.domain.chat.Lenders;
import com.reportix.aisolate.airlock.domain.chat.McpToolClient;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditKeys;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditSink;
import com.reportix.aisolate.airlock.infrastructure.lending.HttpLenders;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.AuditText;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationFilter;
import io.micrometer.observation.ObservationRegistry;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.InstantSource;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** Wires the chat domain: the agent loop with its model and its configured budget. */
@Configuration
public class ChatConfig {

  /** Spring AI's token counter by airlock, as the example dashboard reads it. */
  @Bean
  ObservationFilter modelCallsByAirlock() {
    return ExchangeTracing.MODEL_CALLS_BY_AIRLOCK;
  }

  /** The backend's ingest the controller rendered, or none. */
  @Bean(initMethod = "start", destroyMethod = "close")
  AuditSink auditSink(AirlockProperties properties, MeterRegistry meters) {
    AirlockProperties.Audit audit = properties.audit();
    if (!hasIngest(audit)) {
      return AuditSink.OFF;
    }
    return new AuditSink(
        URI.create(audit.url()),
        Path.of(audit.tokenFile()),
        Path.of(audit.bufferDir()),
        audit.bufferMax().toBytes(),
        audit.failClosed(),
        Duration.ofMillis(500),
        Duration.ofSeconds(30),
        meters);
  }

  /**
   * The install's {@code platform.audit.text}, read once, as the pod starts: a value that is
   * neither mode stops the start, so a near miss is never taken for one, and none is sealed.
   */
  @Bean
  AuditText auditText(AirlockProperties properties) {
    return AuditText.of(properties.audit().text());
  }

  /**
   * The asker's audit keys, on the ingest's port with its token: exactly when the pod seals, an
   * ingest and sealed text, so a development install's pod never asks for one. The system's clock;
   * a test's replaces it.
   */
  @Bean
  AuditKeys auditKeys(
      AirlockProperties properties, AuditText text, ObjectProvider<InstantSource> clock) {
    AirlockProperties.Audit audit = properties.audit();
    if (!hasIngest(audit) || text != AuditText.SEALED) {
      return AuditKeys.OFF;
    }
    return new AuditKeys(
        AuditKeys.keysUrlOf(URI.create(audit.url())),
        Path.of(audit.tokenFile()),
        clock.getIfUnique(InstantSource::system));
  }

  @Bean
  AuditLog auditLog(
      JsonMapper jsonMapper,
      MeterRegistry meters,
      AuditSink sink,
      AuditKeys keys,
      AuditText text,
      AirlockProperties properties) {
    return new AuditLog(
        jsonMapper,
        meters,
        sink,
        properties.audit().stdout(),
        keys,
        properties.audit().failClosed(),
        text);
  }

  private static boolean hasIngest(AirlockProperties.Audit audit) {
    return audit.url() != null && !audit.url().isBlank();
  }

  /**
   * The lending entries the version borrows from, its borrowed.json read from the lending directory
   * at each exchange: blank on a pod started by hand, which then borrows nothing. One client for
   * the pod.
   */
  @Bean
  Lenders lenders(JsonMapper jsonMapper, AirlockProperties properties) {
    return new HttpLenders(HttpLenders.podClient(), jsonMapper, properties.lending().dir());
  }

  /** No registry (a slice without actuator): no spans, no trace id. */
  @Bean
  ExchangeTracing exchangeTracing(ObjectProvider<ObservationRegistry> observations) {
    return new ExchangeTracing(observations.getIfAvailable(() -> ObservationRegistry.NOOP));
  }

  /**
   * One client per LLM of the catalog the controller rendered; a catalog it could not have rendered
   * refuses the start. A discovery pod serves no airlock and reads none.
   */
  @Bean
  Llms llms(
      Environment env,
      AirlockProperties properties,
      AirlockCatalog airlocks,
      RestClient.Builder http,
      ObjectProvider<ObservationRegistry> observations,
      RetryTemplate retry) {
    if (properties.config().discoveryOnly()) {
      return Llms.NONE;
    }
    return Llms.connect(
        catalogOf(airlocks.served(), env::getProperty),
        http,
        observations.getIfAvailable(() -> ObservationRegistry.NOOP),
        retry,
        modelReadTimeout(env));
  }

  /**
   * The model read timeout, which Boot's HTTP clients carry and the model clients that are not
   * Boot's are given: a catalogue LLM's, and a gateway's routes.
   */
  public static Duration modelReadTimeout(Environment env) {
    return env.getProperty(
        "spring.http.client.settings.read-timeout", Duration.class, Duration.ofSeconds(90));
  }

  /**
   * The catalog as the controller renders it for what this pod serves. A pod whose one version is a
   * gateway is given that gateway's models and no main one, and each of them must be there, as a
   * chat version's main one must; a pod whose one version is a connector is given no model at all,
   * since it answers no exchange and forwards to no model; any other pod, one serving several
   * versions among them, has its main one.
   */
  static LlmCatalog catalogOf(List<AirlockDefinition> served, UnaryOperator<String> env) {
    AirlockDefinition only = served.size() == 1 ? served.getFirst() : null;
    AirlockVersionDocument.Gateway gateway = only == null ? null : only.gateway();
    LlmCatalog catalog = LlmCatalog.read(env, only == null || only.chat());
    if (gateway != null) {
      Set<String> given =
          catalog.entries().stream().map(LlmCatalog.Entry::id).collect(Collectors.toSet());
      for (String model : gateway.models()) {
        if (!given.contains(model)) {
          throw new IllegalStateException(
              "gateway model " + model + " is none of the AISOLATE_LLM_<i>_ID");
        }
      }
    }
    return catalog;
  }

  /**
   * Built here rather than annotated, so the exchange budget stays configuration, not a field. The
   * main LLM answers; a {@link ChatModel} bean, a test's scripted one, replaces it.
   */
  @Bean
  AgentLoopService agentLoopService(
      ObjectProvider<ChatModel> chatModels,
      Llms llms,
      McpToolClient toolServer,
      Lenders lenders,
      HandlerCatalog handlerCatalog,
      JsonMapper jsonMapper,
      AirlockProperties properties,
      ExchangeTracing tracing,
      AuditLog auditLog) {
    CatalogLlm main = llms.main();
    return new AgentLoopService(
        chatModels.getIfUnique(() -> main == null ? null : main.chatModel()),
        main == null ? "none" : main.provider(),
        toolServer,
        lenders,
        handlerCatalog,
        jsonMapper,
        properties.exchange().maxDuration(),
        tracing,
        auditLog);
  }
}
