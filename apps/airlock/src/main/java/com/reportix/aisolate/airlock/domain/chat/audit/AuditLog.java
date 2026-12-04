package com.reportix.aisolate.airlock.domain.chat.audit;

import com.reportix.aisolate.config.AuditText;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Objects;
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
 * <p>A pod with an ingest seals, unless its install is a development one ({@code
 * platform.audit.text: clear}): every line it writes, wherever it goes, has its text sealed with
 * the asker's key ({@link AuditSeal}), which admission took through {@link #sealingKey}. Without
 * that key it writes nothing and counts the drop: a sealing pod never writes a clear line. A pod
 * that does not seal writes its lines with {@code "text":"clear"}, and asks for no key: a pod
 * without an ingest, which has no backend to have a key from, whatever the setting says, and a
 * development install's pod with one, to stdout, its buffer and the backend alike. Which of these
 * it is comes from its own configuration alone, never from a caller.
 *
 * <p>The pod's metrics are counted from the same lines, written or dropped, so the two never
 * disagree: {@code aisolate.exchanges} by outcome (refusals included, the door's too), {@code
 * aisolate.refusals} by reason, {@code aisolate.tool.calls} by tool and the {@code
 * aisolate.exchange.duration} timer, each by airlock and version; a call the door relayed counts in
 * {@code aisolate.door.calls} alone, by airlock, version, tool and outcome. Every label comes from
 * a closed set: the served version's names, its tools, the enums. {@code aisolate.audit.dropped}
 * counts the lines not kept.
 */
@Slf4j
public class AuditLog {

  public static final String LOGGER = "aisolate.audit";

  /** The lines not kept: dropped here, or refused for good by the backend ({@link AuditSink}). */
  public static final String DROPPED = "aisolate.audit.dropped";

  /** The calls the door relayed to the version's tools, one per {@code tool_call} line. */
  public static final String DOOR_CALLS = "aisolate.door.calls";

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
  private final boolean seals;

  /** stdout only: no ingest, so no keys, and clear lines whatever the install's setting. */
  public AuditLog(JsonMapper jsonMapper, MeterRegistry meters) {
    this(jsonMapper, meters, AuditSink.OFF, true, AuditKeys.OFF, true, AuditText.SEALED);
  }

  /**
   * @param keys the asker's keys, enabled exactly when the pod {@link #seals}
   * @param failClosed {@code platform.audit.failClosed}: when the key cannot be had, refuse the
   *     request (true) or answer it and drop its line (false)
   * @param text the install's {@code platform.audit.text}: with an ingest, SEALED seals every line
   *     and CLEAR writes it in clear; without one, every line is clear whatever it says
   * @throws IllegalArgumentException keys where the pod does not seal, or none where it does
   */
  public AuditLog(
      JsonMapper jsonMapper,
      MeterRegistry meters,
      AuditSink sink,
      boolean stdout,
      AuditKeys keys,
      boolean failClosed,
      AuditText text) {
    Objects.requireNonNull(text, "text");
    this.seals = sink.enabled() && text == AuditText.SEALED;
    // A pod with keys it will not seal with would ask the backend for them all the same, and one
    // that seals without them would drop every line
    if (keys.enabled() != seals) {
      throw new IllegalArgumentException(
          "keys go exactly with a pod that seals: an ingest and sealed text");
    }
    this.jsonMapper = jsonMapper;
    this.meters = meters;
    this.sink = sink;
    this.stdout = stdout || !sink.enabled();
    this.keys = keys;
    this.failClosed = failClosed;
    meters.gauge("aisolate.audit.buffered.bytes", sink, AuditSink::bufferedBytes);
  }

  /** Whether every line is sealed: an ingest, and the install's text sealed. */
  public boolean seals() {
    return seals;
  }

  /** Whether a new question may be admitted: false while the sink fails closed on a full buffer. */
  public boolean accepting() {
    return sink.accepting();
  }

  /**
   * Null when this pod does not seal, without asking the backend, and when the key cannot be had
   * and the pod does not fail closed. AuditKeyUnavailableException when it does.
   *
   * @param subject the token's {@code sub}: the person the line is sealed for
   */
  public SealingKey sealingKey(String space, String airlock, String version, String subject) {
    if (!seals) return null;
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
    write(event, event.space(), event.airlock(), key);
    count(event);
  }

  /**
   * A call the door relayed: sealed or clear, written or dropped and counted, exactly as {@link
   * #record(AuditEvent, SealingKey)} writes an exchange's line; counted once in {@code
   * aisolate.door.calls}. Never throws.
   */
  public void record(ToolCallLine line, SealingKey key) {
    write(line, line.space(), line.airlock(), key);
    count(line);
  }

  /**
   * The one writer of every kind of line, so no kind is sealed, written or dropped otherwise: each
   * is sealed or clear by {@link #seals} alone, so a door's line is clear exactly where an
   * exchange's is, and never on a sealing pod.
   */
  private void write(Record line, String space, String airlock, SealingKey key) {
    try {
      if (seals && key == null) {
        drop(space, airlock, "no audit key for its asker");
      } else {
        ObjectNode built = jsonMapper.valueToTree(line);
        stripRowValues(built.path("grounding"));
        ObjectNode written = seals ? AuditSeal.seal(built, key, FRESH) : AuditSeal.clear(built);
        String text = jsonMapper.writeValueAsString(written);
        if (stdout) TRAIL.info(text);
        if (!sink.offer(text)) drop(space, airlock, "the buffer is full");
      }
    } catch (RuntimeException unwritable) {
      // The type alone: a message could quote what was said
      drop(
          space,
          airlock,
          "it could not be written (" + unwritable.getClass().getSimpleName() + ")");
    }
  }

  /** The pod's own log, not the trail: names the request, never what was said. */
  private void drop(String space, String airlock, String why) {
    meters.counter(DROPPED).increment();
    log.error("audit line for {}/{} dropped: {}", space, airlock, why);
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

  /** By the version's tool: the door relays no call to a tool the version does not serve. */
  private void count(ToolCallLine line) {
    meters
        .counter(
            DOOR_CALLS,
            "airlock",
            line.airlock(),
            "version",
            line.version(),
            "tool",
            line.tools().getFirst().name(),
            "outcome",
            line.outcome().json())
        .increment();
  }
}
