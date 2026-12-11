package com.reportix.aisolate.airlock.application;

import static com.reportix.aisolate.airlock.support.LentFixture.SECRET;
import static com.reportix.aisolate.airlock.support.LentFixture.UNKNOWN_SECRET;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.domain.airlock.AirlockAdmissionService;
import com.reportix.aisolate.airlock.domain.airlock.AirlockCatalog;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.infrastructure.lending.LendingGate;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.LentFixture;
import com.reportix.aisolate.airlock.support.TestAirlocks;
import com.reportix.aisolate.config.DiscoveredAirlock;
import com.reportix.aisolate.identity.IdentityProperties;
import com.reportix.aisolate.identity.Principal;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.oauth2.jwt.Jwt;
import tools.jackson.databind.json.JsonMapper;

/**
 * The lending entry's controller with no filter before it: the port's filter answers the 404 first
 * on a running pod, so only here does the controller's own guard show that it holds alone.
 */
class LendingControllerTest {

  private static final int LENDING_PORT = 8082;

  private static final String LIST = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}";

  private static final AirlockDefinition V1 =
      TestAirlocks.acmeHr(
          "7b2280eab4b5", "granite", List.of("read_records"), TestAirlocks.NO_HANDLERS);

  private static final AirlockDefinition V2 =
      new AirlockDefinition(
          V1.id(),
          "v2",
          V1.description(),
          V1.revision(),
          V1.spaceId(),
          V1.name(),
          V1.access(),
          V1.model(),
          V1.tools(),
          V1.borrowed(),
          V1.dataSources(),
          V1.systemPrompt(),
          V1.handlers(),
          false,
          null,
          null);

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  @TempDir Path lending;

  static Stream<Arguments> requestsNoLendingProves() {
    return Stream.of(
        arguments(named("a secret no entry holds", UNKNOWN_SECRET), List.of(V1)),
        arguments(named("the right secret, a pod that serves no version", SECRET), List.of()),
        arguments(
            named("the right secret, a pod that serves several versions", SECRET),
            List.of(V1, V2)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("requestsNoLendingProves")
  void givenNoBorrowerProvenOrNoVersionLentFrom_whenTheControllerAloneIsAsked_thenThePorts404(
      String secret, List<AirlockDefinition> served) throws Exception {
    // Arrange: a request on the lending port with a valid token and a stated version; the doors,
    // the calls and the limit are none, so a step past the guard would fail the request
    LentFixture.write(lending);
    LendingGate gate = new LendingGate(lending.toString(), () -> LENDING_PORT);
    IdentityProperties identity =
        new IdentityProperties("https://aisolate.example", Principal.DEFAULT_ROLES_CLAIM, null);
    AirlockAdmissionService admission =
        new AirlockAdmissionService(
            catalogOf(served),
            identity,
            new AuditLog(JsonMapper.builder().build(), new SimpleMeterRegistry()),
            new ExchangeTracing(ObservationRegistry.NOOP));
    LendingController controller =
        new LendingController(
            gate,
            admission,
            identity,
            null,
            null,
            null,
            new ExchangeTracing(ObservationRegistry.NOOP),
            null);
    MockHttpServletRequest request = new MockHttpServletRequest("POST", LendingGate.PATH);
    request.setLocalPort(LENDING_PORT);
    request.addHeader(LendingGate.SECRET_HEADER, secret);
    request.addHeader(LendingGate.VERSION_HEADER, "v1");
    request.setContentType("application/json");
    request.setContent(LIST.getBytes(StandardCharsets.UTF_8));
    MockHttpServletResponse response = new MockHttpServletResponse();

    // Act
    ResponseEntity<?> answered = controller.lending(eric(), null, request, response);

    // Assert: the port's own 404, written whole, and nothing else of the entry ran
    assertThat(answered).isNull();
    assertThat(response.getStatus()).isEqualTo(404);
    assertThat(response.getContentType()).isEqualTo("application/problem+json");
    assertThat(response.getContentAsString()).isEqualTo("{\"status\":404,\"title\":\"Not Found\"}");
    assertThat(audit.lines()).isEmpty();
  }

  /** A person the lending admits: a role of hr-acme's. */
  private static Jwt eric() {
    return Jwt.withTokenValue("t")
        .header("alg", "none")
        .claims(claims ->
            claims.putAll(
                Map.of(
                    "sub",
                    "u-eric",
                    "email",
                    "eric@example.com",
                    "azp",
                    "workforce-chat",
                    "realm_access",
                    Map.of("roles", List.of("employee")))))
        .build();
  }

  private static AirlockCatalog catalogOf(List<AirlockDefinition> served) {
    return new AirlockCatalog() {
      @Override
      public Optional<AirlockDefinition> findAirlock(String id, String version) {
        return served.stream()
            .filter(found -> found.id().equals(id) && found.version().equals(version))
            .findFirst();
      }

      @Override
      public List<DiscoveredAirlock> listAirlocks() {
        return List.of();
      }

      @Override
      public List<AirlockDefinition> served() {
        return served;
      }

      @Override
      public String revision() {
        return "7b2280eab4b5";
      }
    };
  }
}
