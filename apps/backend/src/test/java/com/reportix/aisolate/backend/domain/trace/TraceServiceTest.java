package com.reportix.aisolate.backend.domain.trace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.reportix.aisolate.backend.domain.audit.AuditException;
import com.reportix.aisolate.backend.domain.audit.AuditLine;
import com.reportix.aisolate.backend.domain.audit.AuditRepository;
import com.reportix.aisolate.backend.domain.audit.AuditService;
import com.reportix.aisolate.backend.infrastructure.audit.AuditProperties;
import com.reportix.aisolate.backend.infrastructure.tracing.JaegerClient;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * What TraceIntegrationTest cannot reach with its trace store: none, a path smuggled in, and what a
 * list reads of each line.
 */
class TraceServiceTest {

  @Test
  void givenNoTraceStore_whenATraceIsAsked_then404() {
    // Arrange
    TraceService service = new TraceService(null, Optional.empty(), JsonMapper.builder().build());

    // Act / Assert
    assertThatThrownBy(() -> service.get("4bf92f3577b34da6a3ce929d0e0e4736", null))
        .isInstanceOfSatisfying(
            AuditException.class, e -> assertThat(e.getStatus().value()).isEqualTo(404));
  }

  @Test
  void givenAPageOfTraces_whenListed_thenEachSummaryReadsTheReadablePartAloneNeverAWholeLine() {
    // Arrange: a gateway's answer line, whose sealed answer can pass a megabyte
    JsonMapper json = JsonMapper.builder().build();
    AuditRepository.Row answer =
        new AuditRepository.Row(7, Instant.EPOCH, columns(), "p", "h", null);
    AuditService audit =
        new AuditService(
            null,
            new AuditProperties("key", 8085, 84, null, ""),
            new AuditProperties.Gateway(1_048_576, 1_048_576),
            null) {
          @Override
          public Page traces(
              String space,
              List<String> spaces,
              String airlock,
              String version,
              String from,
              String to,
              String cursor,
              int limit) {
            return new Page(List.of(answer), null);
          }

          @Override
          public Map<Long, String> bodies(List<Long> ids) {
            throw new AssertionError("a whole line was read for a summary");
          }

          @Override
          public Map<Long, String> readable(List<Long> ids) {
            return Map.of(7L, "{\"model\":{\"name\":\"qwen3:8b\"},\"status\":200}");
          }
        };
    TraceService service =
        new TraceService(audit, Optional.of(new JaegerClient("http://localhost:1", json)), json);

    // Act
    TraceService.Page page = service.list(null, null, null, null, null, null, null, 50);

    // Assert
    assertThat(page.traces())
        .singleElement()
        .satisfies(summary -> {
          assertThat(summary.model()).isEqualTo("qwen3:8b");
          assertThat(summary.status()).isEqualTo(200);
        });
  }

  private static AuditLine.Columns columns() {
    return new AuditLine.Columns(
        Instant.EPOCH,
        "hr",
        "models",
        "v1",
        null,
        AuditLine.GATEWAY_ANSWER,
        "4bf92f3577b34da6a3ce929d0e0e4736",
        "u-1",
        "reporting",
        "answered",
        null,
        "pk_00000000000000a1",
        "sealed",
        null,
        null,
        null,
        null,
        214,
        38,
        1657L,
        "qwen");
  }

  @Test
  void givenATraceIdThatIsNotOne_whenAsked_then404BeforeTheStoreIsCalled() {
    // Arrange
    JsonMapper json = JsonMapper.builder().build();
    TraceService service =
        new TraceService(null, Optional.of(new JaegerClient("http://localhost:1", json)), json);

    // Act / Assert
    assertThatThrownBy(() -> service.get("../../api/services", null))
        .isInstanceOfSatisfying(
            AuditException.class, e -> assertThat(e.getMessage()).isEqualTo("unknown trace"));
  }
}
