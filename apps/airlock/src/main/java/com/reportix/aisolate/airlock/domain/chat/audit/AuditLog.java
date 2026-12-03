package com.reportix.aisolate.airlock.domain.chat.audit;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Set;
import java.util.function.IntFunction;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The audit trail: each line handed to the backend through the {@link AuditSink}, and, unless
 * {@code aisolate.audit.stdout} is off, also one JSON object per line on the logger {@code
 * aisolate.audit}, which the pod's logging configuration sends to stdout apart from its own log,
 * for a SIEM to collect. Without an ingest (a headless install) stdout is the only copy, so it is
 * always written.
 *
 * <p>A pod with an ingest seals: every line it writes, wherever it goes, has its text sealed with
 * the asker's key ({@link AuditSeal}), which admission took through {@link #sealingKey}. Without
 * that key it writes nothing and counts the drop: a sealing pod never writes a clear line. A pod
 * without an ingest has no backend to have a key from, so its lines say {@code "text":"clear"}.
 * Which of the two it is comes from its own configuration alone, never from a caller.
 *
 * <p>The pod's metrics are counted from the same events, written or dropped, so the two never
 * disagree: {@code aisolate.exchanges} by outcome (refusals included), {@code aisolate.refusals} by
 * reason, {@code aisolate.tool.calls} by tool and the {@code aisolate.exchange.duration} timer,
 * each by airlock and version. Every label comes from a closed set: the served version's names, its
 * tools, the enums. {@code aisolate.audit.dropped} counts the lines not kept.
 */
@Slf4j
public class AuditLog {

  public static final String LOGGER = "aisolate.audit";

  /** The lines not kept: dropped here, or refused for good by the backend ({@link AuditSink}). */
  public static final String DROPPED = "aisolate.audit.dropped";

  private static final Logger TRAIL = LoggerFactory.getLogger(LOGGER);

  private static final SecureRandom RANDOM = new SecureRandom();

  /** Fresh bytes for every line key and every nonce. */
  private static final IntFunction<byte[]> FRESH =
      size -> {
        byte[] bytes = new byte[size];
        RANDOM.nextBytes(bytes);
        return bytes;
      };

  private final JsonMapper jsonMapper;
  private final MeterRegistry meters;
  private final AuditSink sink;
  private final boolean stdout;
  private final AuditKeys keys;
  private final boolean failClosed;

  /** stdout only: no ingest, so no keys, and clear lines. */
  public AuditLog(JsonMapper jsonMapper, MeterRegistry meters) {
    this(jsonMapper, meters, AuditSink.OFF, true, AuditKeys.OFF, true);
  }

  /**
   * @param keys the asker's keys, enabled exactly when the sink is: a pod with an ingest seals
   * @param failClosed {@code platform.audit.failClosed}: when the key cannot be had, refuse the
   *     request (true) or answer it and drop its line (false)
   * @throws IllegalArgumentException an ingest without keys, or keys without an ingest
   */
  public AuditLog(
      JsonMapper jsonMapper,
      MeterRegistry meters,
      AuditSink sink,
      boolean stdout,
      AuditKeys keys,
      boolean failClosed) {
    if (sink.enabled() != keys.enabled()) {
      throw new IllegalArgumentException("a pod with an ingest seals: its keys go with it");
    }
    this.jsonMapper = jsonMapper;
    this.meters = meters;
    this.sink = sink;
    this.stdout = stdout || !sink.enabled();
    this.keys = keys;
    this.failClosed = failClosed;
    meters.gauge("aisolate.audit.buffered.bytes", sink, AuditSink::bufferedBytes);
  }

  /** Whether a new question may be admitted: false while the sink fails closed on a full buffer. */
  public boolean accepting() {
    return sink.accepting();
  }

  /**
   * Null when this pod does not seal, and when the key cannot be had and the pod does not fail
   * closed. AuditKeyUnavailableException when it does.
   *
   * @param subject the token's {@code sub}: the person the line is sealed for
   */
  public SealingKey sealingKey(String space, String airlock, String version, String subject) {
    if (!sink.enabled()) return null;
    try {
      return keys.keyOf(space, airlock, version, subject);
    } catch (AuditKeyUnavailableException unavailable) {
      // Names the version, never the person
      log.warn(
          "no audit key for an asker of {}/{}/{} ({}): {}",
          space,
          airlock,
          version,
          unavailable.getMessage(),
          failClosed ? "the request is refused" : "its line will be dropped");
      if (failClosed) throw unavailable;
      return null;
    }
  }

  /**
   * A sealing pod: sealed with the key; without one, nothing is written and aisolate.audit.dropped
   * counts it. Any other pod: the clear line.
   *
   * <p>Never throws: the exchange is over, and a line that cannot be written must not undo it. A
   * line that cannot be built or sealed is dropped and counted like one without a key, never
   * written in clear instead.
   *
   * @param key the key admission took for the asker; ignored by a pod that does not seal
   */
  public void record(AuditEvent event, SealingKey key) {
    try {
      if (sink.enabled() && key == null) {
        drop(event, "no audit key for its asker");
      } else {
        ObjectNode built = jsonMapper.valueToTree(event);
        stripRowValues(built.path("grounding"));
        ObjectNode line =
            sink.enabled() ? AuditSeal.seal(built, key, FRESH) : AuditSeal.clear(built);
        String text = jsonMapper.writeValueAsString(line);
        if (stdout) TRAIL.info(text);
        if (!sink.offer(text)) drop(event, "the buffer is full");
      }
    } catch (RuntimeException unwritable) {
      // The type alone: a message could quote what was said
      drop(event, "it could not be written (" + unwritable.getClass().getSimpleName() + ")");
    }
    count(event);
  }

  /** The pod's own log, not the trail: names the request, never what was said. */
  private void drop(AuditEvent event, String why) {
    meters.counter(DROPPED).increment();
    log.error("audit line for {}/{} dropped: {}", event.space(), event.airlock(), why);
  }

  /** What a cell held stays with the rows: the grounding keeps where each figure came from. */
  private static final Set<String> ROW_VALUES = Set.of("value", "subject", "period", "unit");

  private static void stripRowValues(JsonNode node) {
    if (node instanceof ObjectNode object) ROW_VALUES.forEach(object::remove);
    for (JsonNode child : node) stripRowValues(child);
  }

  private void count(AuditEvent event) {
    String airlock = event.airlock();
    String version = event.version();
    meters
        .counter(
            "aisolate.exchanges",
            "airlock",
            airlock,
            "version",
            version,
            "outcome",
            event.outcome().json())
        .increment();
    if (event.event() == AuditEvent.Event.REFUSAL) {
      meters
          .counter(
              "aisolate.refusals", "airlock", airlock, "version", version, "reason", event.reason())
          .increment();
      return;
    }
    event
        .tools()
        .forEach(tool ->
            meters
                .counter(
                    "aisolate.tool.calls",
                    "airlock",
                    airlock,
                    "version",
                    version,
                    "tool",
                    tool.name())
                .increment());
    Timer.builder("aisolate.exchange.duration")
        .tags("airlock", airlock, "version", version)
        .publishPercentileHistogram()
        .register(meters)
        .record(Duration.ofMillis(event.durationMs()));
  }
}
