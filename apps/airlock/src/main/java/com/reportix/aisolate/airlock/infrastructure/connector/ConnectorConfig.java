package com.reportix.aisolate.airlock.infrastructure.connector;

import static com.reportix.aisolate.airlock.infrastructure.connector.ConnectorProperties.given;

import com.reportix.aisolate.airlock.domain.airlock.AirlockAdmissionService;
import com.reportix.aisolate.airlock.domain.airlock.AirlockCatalog;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.domain.connector.ConnectorEntry;
import com.reportix.aisolate.airlock.domain.connector.ExchangedTokens;
import com.reportix.aisolate.airlock.domain.connector.OfferedTools;
import com.reportix.aisolate.airlock.domain.door.DoorLimit;
import com.reportix.aisolate.identity.IdentityProperties;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.AnnotatedTypeMetadata;
import tools.jackson.core.io.JsonStringEncoder;
import tools.jackson.databind.json.JsonMapper;

/**
 * A connector's pod's lending entry, and the start's check (Decision 21). The check runs in every
 * pod, before anything of a connector is made: a pod whose one served version is a connector
 * refuses to start without its tool server's variables, and any other pod refuses one given any of
 * them, a tool server's secret above all, which no other pod holds (design section 5.1), so that no
 * chat or gateway pod makes a connector's entry. Each problem names its variable and never a value,
 * the secret least of all.
 *
 * <p>With {@code aisolate.connector.tool-server} set, it makes the entry and what it asks through:
 * one HTTP client for the identity provider and the tool server (Decision 8); the token endpoint
 * the install gives, else the one the issuer's discovery document names (Decision 4); the RFC 8693
 * exchange as the tool server's client, guarding the audiences the pod accepts; the store of
 * exchanged tokens; the tool server at its address; the pod's one {@link OfferedTools}.
 */
@Configuration
public class ConnectorConfig {

  /**
   * @throws IllegalStateException the pod must not start: every problem {@link #problems} found
   */
  ConnectorConfig(
      AirlockCatalog airlocks,
      ConnectorProperties properties,
      OAuth2ResourceServerProperties resourceServer) {
    List<String> problems = problems(airlocks.served(), properties, audiences(resourceServer));
    if (!problems.isEmpty()) {
      throw new IllegalStateException(String.join("; ", problems));
    }
  }

  @Bean
  @Conditional(ToolServerSet.class)
  ConnectorEntry connectorEntry(
      ConnectorProperties properties,
      OAuth2ResourceServerProperties resourceServer,
      AirlockAdmissionService admission,
      DoorLimit limit,
      AuditLog auditLog,
      ExchangeTracing tracing,
      IdentityProperties identity,
      MeterRegistry meters,
      JsonMapper json) {
    HttpClient http = ConnectorHttp.client();
    TokenEndpoint endpoint =
        given(properties.tokenUri())
            ? TokenEndpoint.given(URI.create(properties.tokenUri()))
            : TokenEndpoint.discovered(
                URI.create(resourceServer.getJwt().getIssuerUri()), http, json);
    List<String> audiences = audiences(resourceServer);
    Rfc8693Exchange exchange =
        new Rfc8693Exchange(
            http,
            endpoint,
            given(properties.clientId()) ? properties.clientId() : audiences.getFirst(),
            properties.clientSecret(),
            properties.audience(),
            Set.copyOf(audiences),
            Rfc8693Exchange.LIMIT,
            json);
    return new ConnectorEntry(
        admission,
        // The wall clock: a grant is held against the tokens' own exp
        new ExchangedTokens(
            exchange, properties.toolServer(), ExchangedTokens.CAPACITY, InstantSource.system()),
        new HttpToolServer(
            http,
            URI.create(properties.url()),
            properties.maxAnswerBytes(),
            HttpToolServer.Limits.FIXED,
            json),
        new OfferedTools(meters),
        limit,
        auditLog,
        tracing,
        identity,
        properties.toolServer());
  }

  /**
   * Decision 21's problems, each naming a variable and never a value; empty when the pod may start.
   *
   * @param served the versions the pod serves: a connector's pod serves its connector alone
   * @param audiences the audiences the pod accepts, {@code
   *     spring.security.oauth2.resourceserver.jwt.audiences}
   */
  static List<String> problems(
      List<AirlockDefinition> served, ConnectorProperties properties, List<String> audiences) {
    List<String> problems = new ArrayList<>();
    if (served.size() != 1 || served.getFirst().connector() == null) {
      // The tool server's id alone would build a connector's entry in a chat or gateway pod; the
      // answer's bound is left out, since its variable has a default every pod binds
      refuseGiven(problems, "AISOLATE_CONNECTOR_TOOL_SERVER", properties.toolServer());
      refuseGiven(problems, "AISOLATE_CONNECTOR_URL", properties.url());
      refuseGiven(problems, "AISOLATE_CONNECTOR_AUDIENCE", properties.audience());
      refuseGiven(problems, "AISOLATE_CONNECTOR_CLIENT_ID", properties.clientId());
      if (given(properties.clientSecret())) {
        problems.add(
            "AISOLATE_CONNECTOR_CLIENT_SECRET is given to a pod that serves no connector: no pod"
                + " but a connector's holds a tool server's secret");
      }
      refuseGiven(problems, "AISOLATE_CONNECTOR_TOKEN_URI", properties.tokenUri());
      return problems;
    }
    String block = served.getFirst().connector().toolServer();
    if (!given(properties.toolServer())) {
      problems.add(
          "AISOLATE_CONNECTOR_TOOL_SERVER is not set: a connector's pod is given the id of the"
              + " tool server it takes its tools from");
    } else if (!properties.toolServer().equals(block)) {
      problems.add(
          "AISOLATE_CONNECTOR_TOOL_SERVER names tool server "
              + quoted(properties.toolServer())
              + ", but the connector takes its tools from "
              + quoted(block));
    }
    if (!given(properties.url())) {
      problems.add(
          "AISOLATE_CONNECTOR_URL is not set: a connector's pod is given its tool server's"
              + " address");
    }
    if (!given(properties.audience())) {
      problems.add(
          "AISOLATE_CONNECTOR_AUDIENCE is not set: a connector's pod asks for a token meant for"
              + " its tool server's audience alone");
    } else if (audiences.contains(properties.audience())) {
      // Every token exchanged for it would name an audience an airlock takes, which the exchange
      // refuses: the pod would start and fail every call
      problems.add(
          "AISOLATE_CONNECTOR_AUDIENCE is one of the audiences the pod accepts"
              + " (spring.security.oauth2.resourceserver.jwt.audiences): a tool server's audience"
              + " is never AIsolate's own");
    }
    if (!given(properties.clientSecret())) {
      problems.add(
          "AISOLATE_CONNECTOR_CLIENT_SECRET is not set: a connector's pod authenticates its"
              + " exchange with its tool server's secret");
    }
    if (properties.maxAnswerBytes() < 1) {
      problems.add(
          "AISOLATE_CONNECTOR_MAX_ANSWER_BYTES is below one: an answer of the tool server may hold"
              + " at least one byte");
    }
    if (!given(properties.clientId()) && audiences.size() != 1) {
      problems.add(
          "AISOLATE_CONNECTOR_CLIENT_ID is not set, and the pod accepts other than one audience:"
              + " the exchange's client is the pod's audience only when it has exactly one");
    }
    return problems;
  }

  /** A tool server's variable given to a pod that serves no connector: named, its value never. */
  private static void refuseGiven(List<String> problems, String variable, String value) {
    if (given(value)) {
      problems.add(
          variable
              + " is given to a pod that serves no connector: a tool server's variables are a"
              + " connector's pod's alone");
    }
  }

  /** The audiences the pod accepts, the blank ones left out. */
  private static List<String> audiences(OAuth2ResourceServerProperties resourceServer) {
    List<String> audiences = resourceServer.getJwt().getAudiences();
    return audiences == null
        ? List.of()
        : audiences.stream().filter(ConnectorProperties::given).toList();
  }

  /**
   * An id in a problem, escaped as a JSON string: an id is the documents' and the controller's,
   * never a secret, but a newline in one would start a line of its own on stdout.
   */
  private static String quoted(String id) {
    return "\"" + new String(JsonStringEncoder.getInstance().quoteAsCharArray(id)) + "\"";
  }

  /**
   * Whether the pod is given a tool server, and so serves a connector's entry. The value is read,
   * never substituted into an expression; an empty one, as an unset variable renders, is none.
   */
  public static final class ToolServerSet implements Condition {
    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
      return given(context.getEnvironment().getProperty("aisolate.connector.tool-server"));
    }
  }
}
