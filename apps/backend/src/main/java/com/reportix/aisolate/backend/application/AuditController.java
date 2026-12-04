package com.reportix.aisolate.backend.application;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonRawValue;
import com.reportix.aisolate.backend.domain.Creator;
import com.reportix.aisolate.backend.domain.audit.AuditException;
import com.reportix.aisolate.backend.domain.audit.AuditExport;
import com.reportix.aisolate.backend.domain.audit.AuditLine;
import com.reportix.aisolate.backend.domain.audit.AuditRepository;
import com.reportix.aisolate.backend.domain.audit.AuditService;
import com.reportix.aisolate.backend.domain.opening.Opened;
import com.reportix.aisolate.backend.domain.opening.OpeningReader;
import com.reportix.aisolate.backend.infrastructure.audit.AuditProperties;
import com.reportix.aisolate.backend.infrastructure.security.Access;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * The audit trail as the AIsolate UI, the CLI and an auditor read it (docs/api.md): the admin and
 * the auditor all of it, a developer the events of the spaces they develop. A read that names an
 * opening ({@code opening=<id>}) is its requester's, and the lines it covers carry their text in
 * {@code opened}; without one, every answer is as it was before openings.
 */
@RestController
@RequestMapping("/v1/audit")
@RequiredArgsConstructor
public class AuditController {

  private final AuditService audit;
  private final AuditExport exports;
  private final OpeningReader reader;
  private final Access access;
  private final AuditProperties properties;

  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  public record Figures(int sourced, int computed, int unsourced, int mismatch) {}

  /**
   * A line's readable part: never its text, which the line holds sealed, or in its body alone when
   * clear.
   *
   * @param text {@code sealed}, or {@code clear} for a line stored before sealing or a development
   *     install's
   * @param keyId the person's key the text is sealed with; null when clear
   * @param modelId the gateway's model id on a gateway's line; null on an exchange or a refusal
   * @param opened for a line the read's opening covers, its question; left out for any other
   */
  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  public record SummaryDTO(
      long id,
      Instant receivedAt,
      Instant ts,
      String event,
      String space,
      String airlock,
      String version,
      String revision,
      String traceId,
      String user,
      String client,
      String outcome,
      String reason,
      String text,
      String keyId,
      Figures figures,
      Integer inputTokens,
      Integer outputTokens,
      Long durationMs,
      String modelId,
      @JsonInclude(JsonInclude.Include.NON_NULL) OpenedSummary opened) {

    /** A line as listed, with what the read's opening opened of it: null for none. */
    static SummaryDTO of(AuditRepository.Row row, Opened opened) {
      AuditLine.Columns c = row.columns();
      // A line without its four counts reports none, which is not zero.
      Figures figures =
          c.sourced() == null
                  || c.computed() == null
                  || c.unsourced() == null
                  || c.mismatch() == null
              ? null
              : new Figures(c.sourced(), c.computed(), c.unsourced(), c.mismatch());
      return new SummaryDTO(
          row.id(),
          row.receivedAt(),
          c.ts(),
          c.event(),
          c.space(),
          c.airlock(),
          c.version(),
          c.revision(),
          c.traceId(),
          c.user(),
          c.client(),
          c.outcome(),
          c.reason(),
          c.textMode(),
          c.keyId(),
          figures,
          c.inputTokens(),
          c.outputTokens(),
          c.durationMs(),
          c.modelId(),
          opened == null ? null : new OpenedSummary(opened.status(), opened.question()));
    }
  }

  /**
   * What the list says of a covered line: its status and, opened, its question alone; the rest is
   * read line by line.
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record OpenedSummary(String status, String question) {

    /** The status alone, as {@link Opened#toString}: never the question. */
    @Override
    public String toString() {
      return "OpenedSummary[status=" + status + "]";
    }
  }

  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  public record PageDTO(List<SummaryDTO> events, String nextCursor) {}

  /**
   * {@code event} is the stored line itself, not a re-rendering of it, opened or not: its hash
   * verifies from what the reader received.
   *
   * @param opened for a line the read's opening covers, its text or that it cannot be opened; left
   *     out for any other
   */
  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  public record EventDTO(
      long id,
      Instant receivedAt,
      String prevHash,
      String hash,
      @JsonRawValue String event,
      @JsonInclude(JsonInclude.Include.NON_NULL) Opened opened) {

    static EventDTO of(AuditRepository.Row row, Opened opened) {
      return new EventDTO(
          row.id(), row.receivedAt(), row.prevHash(), row.hash(), row.body(), opened);
    }
  }

  /**
   * The JSON export: each line as {@code GET /events/{id}} gives it, newest first, with what the
   * export's opening opened of it.
   */
  public record ExportDTO(List<EventDTO> events) {}

  @GetMapping("/events")
  @PreAuthorize(Access.AUDIT_READER)
  public PageDTO list(
      @RequestParam(required = false) String space,
      @RequestParam(required = false) String airlock,
      @RequestParam(required = false) String version,
      @RequestParam(required = false) String user,
      @RequestParam(required = false) String outcome,
      @RequestParam(name = "trace_id", required = false) String traceId,
      @RequestParam(name = "key_id", required = false) String keyId,
      @RequestParam(required = false) String q,
      @RequestParam(required = false) String from,
      @RequestParam(required = false) String to,
      @RequestParam(required = false) String cursor,
      @RequestParam(defaultValue = "50") int limit,
      @RequestParam(required = false) String opening) {
    Long openingId = openingId(opening);
    requireAudited(space);
    AuditService.Page page =
        audit.list(
            space,
            access.auditedSpaces(),
            airlock,
            version,
            user,
            outcome,
            traceId,
            keyId,
            q,
            from,
            to,
            cursor,
            limit);
    Map<Long, Opened> opened = openingId == null ? Map.of() : reader.read(openingId, page.events());
    return new PageDTO(
        page.events().stream().map(row -> SummaryDTO.of(row, opened.get(row.id()))).toList(),
        page.nextCursor());
  }

  @GetMapping("/events/{id}")
  @PreAuthorize(Access.AUDIT_READER)
  public EventDTO get(@PathVariable long id, @RequestParam(required = false) String opening) {
    Long openingId = openingId(opening);
    AuditRepository.Row row = audit.find(id);
    requireAudited(row.columns().space());
    Opened opened = openingId == null ? null : reader.read(openingId, List.of(row)).get(row.id());
    return EventDTO.of(row, opened);
  }

  /**
   * Every line the list finds for the filters, the search and the period, as one file to download:
   * the JSON every line, up to {@link AuditService#exported}'s bound, the PDF and the XBRL report
   * an airlock's lines alone. With {@code opening}, the lines it covers hold their text, and the
   * export is one read on its record.
   */
  @GetMapping("/export")
  @PreAuthorize(Access.AUDIT_READER)
  public ResponseEntity<?> export(
      @AuthenticationPrincipal Jwt jwt,
      @RequestParam String format,
      @RequestParam(required = false) String space,
      @RequestParam(required = false) String airlock,
      @RequestParam(name = "key_id", required = false) String keyId,
      @RequestParam(required = false) String q,
      @RequestParam(required = false) String from,
      @RequestParam(required = false) String to,
      @RequestParam(required = false) String opening) {
    requireFormat(format);
    Long openingId = openingId(opening);
    requireAudited(space);
    List<AuditRepository.Row> rows =
        format.equals("json")
            ? audit.exported(space, access.auditedSpaces(), airlock, keyId, q, from, to)
            : audit.reported(space, access.auditedSpaces(), airlock, keyId, q, from, to);
    Instant now = Instant.now();
    return file(
        jwt,
        format,
        rows,
        opened(openingId, format, rows),
        openingId,
        "aisolate-audit-" + LocalDate.ofInstant(now, ZoneOffset.UTC),
        space,
        q,
        from,
        to,
        now);
  }

  /**
   * One event alone, as one file to download: the report of that exchange or refusal, or a
   * gateway's line as JSON, which the PDF and the XBRL report do not hold. With {@code opening},
   * its text when the opening covers it.
   *
   * @throws AuditException 400 for a gateway's line asked as PDF or XBRL, which would be a report
   *     of no event
   */
  @GetMapping("/events/{id}/export")
  @PreAuthorize(Access.AUDIT_READER)
  public ResponseEntity<?> exportEvent(
      @AuthenticationPrincipal Jwt jwt,
      @PathVariable long id,
      @RequestParam String format,
      @RequestParam(required = false) String opening) {
    requireFormat(format);
    Long openingId = openingId(opening);
    AuditRepository.Row row = audit.find(id);
    String space = row.columns().space();
    requireAudited(space);
    if (!format.equals("json") && AuditExport.reported(List.of(row)).isEmpty()) {
      throw new AuditException(HttpStatus.BAD_REQUEST, "export a gateway line as JSON");
    }
    List<AuditRepository.Row> rows = List.of(row);
    return file(
        jwt,
        format,
        rows,
        opened(openingId, format, rows),
        openingId,
        "aisolate-audit-event-" + id,
        space,
        null,
        null,
        null,
        Instant.now());
  }

  /**
   * What the opening opened of the lines the file holds, by id, in one read for them all, recorded
   * before any file is built; empty without an opening. The PDF and the XBRL report leave a
   * gateway's lines out, so their read leaves them out too: the record names no gateway line the
   * file leaves out. With none left, the read still refuses an opening that is not the caller's or
   * not open, and records nothing.
   */
  private Map<Long, Opened> opened(Long openingId, String format, List<AuditRepository.Row> rows) {
    if (openingId == null) return Map.of();
    return reader.read(openingId, format.equals("json") ? rows : AuditExport.reported(rows));
  }

  private static void requireFormat(String format) {
    if (!List.of("pdf", "json", "xbrl").contains(format)) {
      throw new AuditException(HttpStatus.BAD_REQUEST, "format: pdf, json or xbrl");
    }
  }

  private ResponseEntity<?> file(
      Jwt jwt,
      String format,
      List<AuditRepository.Row> rows,
      Map<Long, Opened> opened,
      Long openingId,
      String name,
      String space,
      String q,
      String from,
      String to,
      Instant now) {
    return switch (format) {
      case "json" ->
          attachment(name + ".json", MediaType.APPLICATION_JSON)
              .body(
                  new ExportDTO(
                      rows.stream().map(row -> EventDTO.of(row, opened.get(row.id()))).toList()));
      case "pdf" -> {
        String email = jwt.getClaimAsString("email");
        String by = Creator.of(jwt.getClaims()).name() + (email == null ? "" : " (" + email + ")");
        yield attachment(name + ".pdf", MediaType.APPLICATION_PDF)
            .body(
                exports.pdf(
                    rows, opened, new AuditExport.Heading(space, q, from, to, now, by, openingId)));
      }
      default ->
          attachment(name + ".xbrl", MediaType.APPLICATION_XML)
              .body(exports.xbrl(rows, opened, from, to));
    };
  }

  private static ResponseEntity.BodyBuilder attachment(String filename, MediaType type) {
    return ResponseEntity.ok()
        .contentType(type)
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.attachment().filename(filename).build().toString());
  }

  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  public record DataErrorDTO(AuditService.DataError dataError) {}

  /**
   * Whether the airlock's newest exchange that called a tool could read its data sources; one
   * version's when {@code version} is given.
   */
  @GetMapping("/data-error")
  @PreAuthorize(Access.AUDIT_READER)
  public DataErrorDTO dataError(
      @RequestParam String space,
      @RequestParam String airlock,
      @RequestParam(required = false) String version) {
    requireAudited(space);
    return new DataErrorDTO(audit.dataError(space, airlock, version).orElse(null));
  }

  /**
   * @param text {@code sealed}, or {@code clear} in a development install
   */
  public record TextDTO(String text) {}

  /**
   * Whether this install seals its audit text: the AIsolate UI shows a development install's notice
   * on every page, so anyone signed in may ask. It says nothing of any line.
   */
  @GetMapping("/text")
  @PreAuthorize(Access.SIGNED_IN)
  public TextDTO text() {
    return new TextDTO(properties.textMode().json());
  }

  @GetMapping("/verify")
  @PreAuthorize(Access.AUDIT_READER)
  public AuditService.Verification verify(
      @RequestParam(required = false) String space,
      @RequestParam(required = false) String airlock) {
    requireAudited(space);
    return audit.verify(space, airlock);
  }

  /**
   * The opening a read names, read here, after the endpoint's role, so a caller the role refuses is
   * told 403 whatever it sent; null when it names none.
   *
   * @throws AuditException 400 {@code opening: an opening's id}
   */
  private static Long openingId(String opening) {
    if (opening == null || opening.isBlank()) {
      return null;
    }
    try {
      return Long.parseLong(opening);
    } catch (NumberFormatException e) {
      throw new AuditException(HttpStatus.BAD_REQUEST, "opening: an opening's id");
    }
  }

  /** A developer asking for another space's audit gets the 403 its pages give. */
  private void requireAudited(String space) {
    if (space != null && !space.isBlank() && access.auditedSpaces() != null) {
      access.developer(space);
    }
  }
}
