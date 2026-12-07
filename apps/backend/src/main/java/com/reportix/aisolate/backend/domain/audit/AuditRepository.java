package com.reportix.aisolate.backend.domain.audit;

import com.reportix.aisolate.backend.domain.airlock.AirlockVersion;
import com.reportix.aisolate.backend.domain.lending.LendingDTO;
import com.reportix.aisolate.config.BorrowedTool;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The {@code audit_events} table. Every statement but the retention's runs inside a transaction
 * that first became {@code aisolate_audit_writer} ({@link #becomeWriter}): INSERT and SELECT, so
 * this code path cannot change or remove a line even by mistake.
 */
@Repository
@RequiredArgsConstructor
public class AuditRepository {

  /** The class half of the chain locks: apart from every other advisory lock of the backend. */
  private static final int CHAIN_LOCK = 0x41554454; // "AUDT"

  private static final String COLUMNS =
      "id, received_at, ts, space, airlock, version, revision, event, trace_id, user_email,"
          + " client, outcome, reason, key_id, text_mode, figures_sourced, figures_computed,"
          + " figures_unsourced, figures_mismatch, input_tokens, output_tokens, duration_ms,"
          + " model_id";

  private final JdbcClient db;

  /** A stored line: its columns, its link in the chain, its body when asked for. */
  public record Row(
      long id,
      Instant receivedAt,
      AuditLine.Columns columns,
      String prevHash,
      String hash,
      String body) {}

  /**
   * @param spaces the only spaces to list, a developer's; null for every space
   * @param keyId only the lines sealed with this person's key: an opening's
   * @param oneRowPerTrace a gateway call's request line left out once its answer line is stored
   *     within the period, so the call is listed once
   * @param gatewayLines whether a gateway's lines are among those listed: the PDF and the XBRL
   *     report leave them out, here, before any body is read
   */
  public record Filter(
      String space,
      List<String> spaces,
      String airlock,
      String version,
      String user,
      String outcome,
      String traceId,
      String keyId,
      String search,
      Instant from,
      Instant to,
      boolean oneRowPerTrace,
      boolean gatewayLines) {}

  /** What the Audit page's one search box looks in: the readable columns, the text being sealed. */
  private static final List<String> SEARCHED =
      List.of("space", "airlock", "version", "user_email", "client", "trace_id");

  /** Until the transaction ends. */
  public void becomeWriter() {
    db.sql("SET LOCAL ROLE aisolate_audit_writer").update();
  }

  /** One airlock's lines are chained one at a time, across replicas and versions. */
  public void lockChain(String space, String airlock) {
    db.sql("SELECT pg_advisory_xact_lock(?, ?)")
        .params(CHAIN_LOCK, (space + "/" + airlock).hashCode())
        .query()
        .listOfRows();
  }

  public Optional<Long> findRepeat(String space, String airlock, String digest) {
    return db.sql(
            "SELECT id FROM audit_events WHERE digest = ? AND space = ? AND airlock = ? LIMIT 1")
        .params(digest, space, airlock)
        .query(Long.class)
        .optional();
  }

  /** The hash of the airlock's newest line. */
  public Optional<String> head(String space, String airlock) {
    return db.sql(
            "SELECT hash FROM audit_events WHERE space = ? AND airlock = ? ORDER BY id DESC LIMIT"
                + " 1")
        .params(space, airlock)
        .query(String.class)
        .optional();
  }

  public long insert(AuditLine line, String prevHash, String hash) {
    AuditLine.Columns c = line.columns();
    return db.sql(
            "INSERT INTO audit_events (ts, space, airlock, version, revision, event, trace_id,"
                + " user_email, client, outcome, reason, key_id, text_mode, figures_sourced,"
                + " figures_computed, figures_unsourced, figures_mismatch, input_tokens,"
                + " output_tokens, duration_ms, model_id, body, digest, prev_hash, hash) VALUES (?,"
                + " ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
                + " RETURNING id")
        .params(
            Timestamp.from(c.ts()),
            c.space(),
            c.airlock(),
            c.version(),
            c.revision(),
            c.event(),
            c.traceId(),
            c.user(),
            c.client(),
            c.outcome(),
            c.reason(),
            c.keyId(),
            c.textMode(),
            c.sourced(),
            c.computed(),
            c.unsourced(),
            c.mismatch(),
            c.inputTokens(),
            c.outputTokens(),
            c.durationMs(),
            c.modelId(),
            line.body(),
            line.digest(),
            prevHash,
            hash)
        .query(Long.class)
        .single();
  }

  /** Newest first, below {@code before} when given; no body. */
  public List<Row> list(Filter f, Long before, int limit) {
    List<Object> params = new ArrayList<>();
    String where = where(f, before, params);
    params.add(limit);
    return db.sql(
            "SELECT "
                + COLUMNS
                + ", prev_hash, hash, NULL AS body FROM audit_events"
                + where
                + " ORDER BY id DESC LIMIT ?")
        .params(params)
        .query(AuditRepository::readRow)
        .list();
  }

  /**
   * The stored size of every line the filter finds, in bytes: the length PostgreSQL keeps beside
   * each body, so no body is read.
   */
  public long size(Filter f) {
    List<Object> params = new ArrayList<>();
    String where = where(f, null, params);
    return db.sql("SELECT coalesce(sum(octet_length(body)), 0) FROM audit_events" + where)
        .params(params)
        .query(Long.class)
        .single();
  }

  /** The WHERE clause of the filter, below {@code before} when given; its values added in order. */
  private static String where(Filter f, Long before, List<Object> params) {
    StringBuilder where = new StringBuilder(" WHERE true");
    add(where, params, "space = ?", f.space());
    add(
        where,
        params,
        "space = ANY(?)",
        f.spaces() == null ? null : f.spaces().toArray(String[]::new));
    add(where, params, "airlock = ?", f.airlock());
    add(where, params, "version = ?", f.version());
    add(where, params, "lower(user_email) = lower(?)", f.user());
    add(where, params, "outcome = ?", f.outcome());
    add(where, params, "trace_id = ?", f.traceId());
    add(where, params, "key_id = ?", f.keyId());
    // strpos, not LIKE: a % or _ typed in the search is a character, not a wildcard.
    if (f.search() != null) {
      where.append(
          SEARCHED.stream()
              .map(c -> "strpos(lower(coalesce(" + c + ", '')), lower(?)) > 0")
              .collect(Collectors.joining(" OR ", " AND (", ")")));
      SEARCHED.forEach(c -> params.add(f.search()));
    }
    add(where, params, "ts >= ?", f.from() == null ? null : Timestamp.from(f.from()));
    add(where, params, "ts < ?", f.to() == null ? null : Timestamp.from(f.to()));
    add(where, params, "id < ?", before);
    if (!f.gatewayLines()) {
      where.append(
          " AND event NOT IN ('"
              + AuditLine.GATEWAY_REQUEST
              + "', '"
              + AuditLine.GATEWAY_ANSWER
              + "')");
    }
    if (f.oneRowPerTrace()) {
      // Its answer line, of the same version, as the pod that wrote both lines tells it, and
      // within the period: an answer after its end is not listed, so its request line stands for
      // the call. An answer line is never before its request line, so the period's start holds it.
      where.append(
          " AND NOT (event = '"
              + AuditLine.GATEWAY_REQUEST
              + "' AND EXISTS (SELECT 1 FROM audit_events answer WHERE answer.event = '"
              + AuditLine.GATEWAY_ANSWER
              + "' AND answer.trace_id = audit_events.trace_id AND answer.space ="
              + " audit_events.space AND answer.airlock = audit_events.airlock AND answer.version"
              + " = audit_events.version");
      add(where, params, "answer.ts < ?", f.to() == null ? null : Timestamp.from(f.to()));
      where.append("))");
    }
    return where.toString();
  }

  /**
   * The newest exchange of this airlock that called a tool of its own, with its body; of one
   * version of it when {@code version} is given. A call whose entry names a {@code lender}, of any
   * value, is a borrowed one, and an exchange of borrowed calls alone read none of the airlock's
   * data sources, so it is passed over.
   */
  public Optional<Row> latestToolExchange(String space, String airlock, String version) {
    return db.sql(
            "SELECT "
                + COLUMNS
                + ", prev_hash, hash, body FROM audit_events WHERE space = ? AND airlock = ? AND"
                + " (?::text IS NULL OR version = ?) AND event = 'exchange' AND EXISTS (SELECT 1"
                + " FROM jsonb_array_elements(CASE WHEN jsonb_typeof(body::jsonb -> 'tools') ="
                + " 'array' THEN body::jsonb -> 'tools' ELSE '[]'::jsonb END) t WHERE t ->"
                + " 'lender' IS NULL) ORDER BY id DESC LIMIT 1")
        .params(space, airlock, version, version)
        .query(AuditRepository::readRow)
        .optional();
  }

  /**
   * What one version's exchanges came to, in numbers.
   *
   * @param exchanges its {@code exchange} lines; a {@code refusal} line is no exchange
   * @param dontKnow those of them whose outcome is {@code dont_know}
   * @param pass the {@code PASS} verdicts its verifiers gave over all of them, as each line lists
   *     its verifiers; a line that lists none adds none
   * @param warn the {@code WARN} verdicts, counted alike
   * @param fail the {@code FAIL} verdicts, counted alike
   */
  public record Counts(long exchanges, long dontKnow, long pass, long warn, long fail) {}

  /**
   * The counts of the version's exchanges ({@link Counts}). Only the lines the trail still holds
   * are counted: the months retention dropped are gone, and what they counted with them. {@code
   * body} is text, which the chain hashes as sent, so it is read as JSON here, and verifiers that
   * are no list read as none.
   *
   * @param since when the version was created: the trail is kept by names, so a line received
   *     before is one of an earlier version of the same name, and the months before it, the trail's
   *     partitions, are not read
   */
  public Counts countsOf(String space, String airlock, String version, Instant since) {
    return db.sql(
            "SELECT count(*) AS exchanges, count(*) FILTER (WHERE e.outcome = 'dont_know') AS"
                + " dont_know, coalesce(sum(v.pass), 0) AS pass, coalesce(sum(v.warn), 0) AS"
                + " warn, coalesce(sum(v.fail), 0) AS fail FROM audit_events e CROSS JOIN LATERAL"
                + " (SELECT e.body::jsonb -> 'verifiers' AS verifiers) b CROSS JOIN LATERAL"
                + " (SELECT count(*) FILTER (WHERE x ->> 'verdict' = 'PASS') AS pass, count(*)"
                + " FILTER (WHERE x ->> 'verdict' = 'WARN') AS warn, count(*) FILTER (WHERE x"
                + " ->> 'verdict' = 'FAIL') AS fail FROM jsonb_array_elements(CASE WHEN"
                + " jsonb_typeof(b.verifiers) = 'array' THEN b.verifiers ELSE '[]'::jsonb END)"
                + " x) v WHERE e.space = ? AND e.airlock = ? AND e.version = ? AND e.event ="
                + " 'exchange' AND e.received_at >= ?")
        .params(space, airlock, version, Timestamp.from(since))
        .query((rs, n) ->
            new Counts(
                rs.getLong("exchanges"),
                rs.getLong("dont_know"),
                rs.getLong("pass"),
                rs.getLong("warn"),
                rs.getLong("fail")))
        .single();
  }

  /**
   * The calls a lending airlock lent to each borrowing airlock, by UTC day, in numbers alone: its
   * {@code tool_call} lines that name a {@code borrower}, which only the body holds, so the body is
   * read as JSON. A {@code refusal} is no call, and a call through the airlock's own door names no
   * borrower: both stay in the audit, uncounted. People are the distinct {@code user_email} among
   * the calls; a machine client's call counts as one person, under the token's {@code sub} its line
   * names as the user. No text and no e-mail is returned. Run inside {@link #becomeWriter}'s
   * transaction, as {@link #countsOf} is.
   *
   * @param since the lines received from then on, so the trail's partitions before it are not read.
   *     Each line counts on the UTC day its pod dated it, if that day is after the one {@code
   *     since} falls in and not after the one {@code now} falls in: whole days only, and a pod's
   *     clock adds none. With {@code since} N days back from {@code now}, the days are the N ending
   *     today, and a borrower has at most N rows.
   * @param now the instant {@code since} was worked out from, by the backend's clock, which alone
   *     sets both ends: a line its pod dated ahead of that clock waits until its day comes, then
   *     counts, whenever the trail received it
   * @return by the borrower's space, its id, then the day
   */
  public List<LendingDTO.DayCount> lentCallsByDay(
      String space, String airlock, Instant since, Instant now) {
    // ?? is the driver's escape for jsonb's key operator ?, which would read as a parameter.
    return db.sql(
            "SELECT b.borrower ->> 'space' AS borrower_space, b.borrower ->> 'airlock' AS"
                + " borrower, (e.ts AT TIME ZONE 'UTC')::date AS day, count(*) AS calls,"
                + " count(DISTINCT e.user_email) AS people FROM audit_events e CROSS JOIN LATERAL"
                + " (SELECT e.body::jsonb -> 'borrower' AS borrower) b WHERE e.event = 'tool_call'"
                + " AND e.space = ? AND e.airlock = ? AND e.received_at >= ? AND e.body::jsonb ??"
                + " 'borrower' AND (e.ts AT TIME ZONE 'UTC')::date > ? AND (e.ts AT TIME ZONE"
                + " 'UTC')::date <= ? GROUP BY 1, 2, 3 ORDER BY 1, 2, 3")
        .params(
            space,
            airlock,
            Timestamp.from(since),
            // Their UTC days, worked out here: a timestamp parameter's zone is the driver's to
            // choose.
            since.atOffset(ZoneOffset.UTC).toLocalDate(),
            now.atOffset(ZoneOffset.UTC).toLocalDate())
        .query((rs, n) ->
            new LendingDTO.DayCount(
                rs.getString("borrower_space"),
                rs.getString("borrower"),
                rs.getObject("day", LocalDate.class),
                rs.getLong("calls"),
                rs.getLong("people")))
        .list();
  }

  /**
   * The errors of a version's borrowed tools, from its own {@code exchange} lines: each {@code
   * tools} entry that names a {@code lender} and an {@code error}, by the lender's airlock, and
   * each {@code unavailable} entry, a borrowed tool it could not offer, by the airlock its name
   * names. An entry without an error word, or one whose airlock cannot be read, says no error of a
   * lending airlock and is not counted. The body holds them alone, so it is read as JSON. Numbers
   * and error words only: the borrowing team's own lines, telling no more of a lending airlock than
   * its pod logged. Run inside {@link #becomeWriter}'s transaction, as {@link #countsOf} is.
   *
   * @param since the lines received from then on, so the trail's partitions before it are not read
   * @return by lending airlock, each with the count of each error word, both in their natural
   *     order; an airlock without an error is absent
   */
  public List<AirlockVersion.BorrowedErrors> borrowedErrors(
      String space, String airlock, String version, Instant since) {
    Map<String, Map<String, Long>> byLender = new TreeMap<>();
    // The lines are read once, then their two lists: a borrowed call's lender is in the entry, an
    // unavailable tool's only in its name, parsed below as every borrowed name is parsed.
    db.sql(
            "WITH lines AS (SELECT e.body::jsonb AS body FROM audit_events e WHERE e.space = ? AND"
                + " e.airlock = ? AND e.version = ? AND e.event = 'exchange' AND e.received_at >="
                + " ?) SELECT t -> 'lender' ->> 'airlock' AS lender, NULL::text AS name, t ->>"
                + " 'error' AS error, count(*) AS n FROM lines CROSS JOIN LATERAL"
                + " jsonb_array_elements(CASE WHEN jsonb_typeof(body -> 'tools') = 'array' THEN"
                + " body -> 'tools' ELSE '[]'::jsonb END) t WHERE jsonb_typeof(t -> 'lender' ->"
                + " 'airlock') = 'string' AND jsonb_typeof(t -> 'error') = 'string' GROUP BY 1, 2,"
                + " 3 UNION ALL SELECT NULL::text, u ->> 'name', u ->> 'error', count(*) FROM lines"
                + " CROSS JOIN LATERAL jsonb_array_elements(CASE WHEN jsonb_typeof(body ->"
                + " 'unavailable') = 'array' THEN body -> 'unavailable' ELSE '[]'::jsonb END) u"
                + " WHERE jsonb_typeof(u -> 'name') = 'string' AND jsonb_typeof(u -> 'error') ="
                + " 'string' GROUP BY 1, 2, 3")
        .params(space, airlock, version, Timestamp.from(since))
        .query(
            (RowCallbackHandler)
                rs -> {
                  String lender = rs.getString("lender");
                  if (lender == null) {
                    BorrowedTool tool = BorrowedTool.parse(rs.getString("name"));
                    lender = tool == null ? null : tool.airlock();
                  }
                  if (lender != null) {
                    byLender
                        .computeIfAbsent(lender, named -> new TreeMap<>())
                        .merge(rs.getString("error"), rs.getLong("n"), Long::sum);
                  }
                });
    return byLender.entrySet().stream()
        .map(lender ->
            new AirlockVersion.BorrowedErrors(
                lender.getKey(), Collections.unmodifiableMap(lender.getValue())))
        .toList();
  }

  /**
   * The newest line (highest id) sealed with the person's key {@code keyId} within a scope, whose
   * {@code user} and {@code client} a request to read their lines records; no body.
   *
   * @param space its lines alone; null for every space's
   * @param airlock its lines alone, within {@code space}; null for every airlock's
   */
  public Optional<Row> newestUnderKey(String keyId, String space, String airlock) {
    return db.sql(
            "SELECT "
                + COLUMNS
                + ", prev_hash, hash, NULL AS body FROM audit_events WHERE key_id = ? AND"
                + " (?::text IS NULL OR space = ?) AND (?::text IS NULL OR airlock = ?) ORDER BY"
                + " id DESC LIMIT 1")
        .params(keyId, space, space, airlock, airlock)
        .query(AuditRepository::readRow)
        .optional();
  }

  public Optional<Row> find(long id) {
    return db.sql("SELECT " + COLUMNS + ", prev_hash, hash, body FROM audit_events WHERE id = ?")
        .param(id)
        .query(AuditRepository::readRow)
        .optional();
  }

  /** The bodies of these lines, by id. */
  public Map<Long, String> bodies(List<Long> ids) {
    return bodies("body", ids);
  }

  /**
   * The readable part of these lines, by id: each body without its {@code sealed}, which PostgreSQL
   * takes off, so a sealed part of a megabyte never reaches the backend. Not as stored: keys
   * reordered, as a JSON value of PostgreSQL's, for reading alone.
   */
  public Map<Long, String> readable(List<Long> ids) {
    return bodies("(body::jsonb - 'sealed')::text", ids);
  }

  private Map<Long, String> bodies(String body, List<Long> ids) {
    Map<Long, String> bodies = new HashMap<>();
    db.sql("SELECT id, " + body + " AS body FROM audit_events WHERE id = ANY(?)")
        .param(ids.toArray(Long[]::new))
        .query((RowCallbackHandler) rs -> bodies.put(rs.getLong("id"), rs.getString("body")));
    return bodies;
  }

  /**
   * The airlock's chain from {@code after} on, oldest first, a page of it: at most {@code limit}
   * lines and, past the first, {@code maxBytes} of them, their stored sizes read before any body.
   */
  public List<Row> chain(String space, String airlock, long after, int limit, long maxBytes) {
    List<long[]> sizes =
        db.sql(
                "SELECT id, octet_length(body) FROM audit_events WHERE space = ? AND airlock = ?"
                    + " AND id > ? ORDER BY id LIMIT ?")
            .params(space, airlock, after, limit)
            .query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2)})
            .list();
    long last = after;
    long bytes = 0;
    for (long[] line : sizes) {
      if (last != after && bytes + line[1] > maxBytes) break;
      bytes += line[1];
      last = line[0];
    }
    if (last == after) return List.of();
    return db.sql(
            "SELECT "
                + COLUMNS
                + ", prev_hash, hash, body FROM audit_events WHERE space = ? AND airlock = ?"
                + " AND id > ? AND id <= ? ORDER BY id")
        .params(space, airlock, after, last)
        .query(AuditRepository::readRow)
        .list();
  }

  public record Extent(long events, Long firstId, Long lastId) {}

  public Extent extent(String space, String airlock) {
    return db.sql(
            "SELECT count(*), min(id), max(id) FROM audit_events WHERE space = ? AND airlock = ?")
        .params(space, airlock)
        .query((rs, n) ->
            new Extent(rs.getLong(1), rs.getObject(2, Long.class), rs.getObject(3, Long.class)))
        .single();
  }

  // Retention, as the owner: the writer may not create or drop a partition.

  public void ensurePartition(Instant day) {
    db.sql("SELECT audit_events_partition((? AT TIME ZONE 'UTC')::date)")
        .param(Timestamp.from(day))
        .query()
        .listOfRows();
  }

  public int countAll() {
    return db.sql("SELECT count(*)::int FROM audit_events").query(Integer.class).single();
  }

  public int dropBefore(Instant keepFrom) {
    return db.sql("SELECT audit_events_drop_before((? AT TIME ZONE 'UTC')::date)")
        .param(Timestamp.from(keepFrom))
        .query(Integer.class)
        .single();
  }

  private static void add(StringBuilder where, List<Object> params, String clause, Object value) {
    if (value != null) {
      where.append(" AND ").append(clause);
      params.add(value);
    }
  }

  private static Row readRow(ResultSet rs, int n) throws SQLException {
    return new Row(
        rs.getLong("id"),
        rs.getObject("received_at", OffsetDateTime.class).toInstant(),
        new AuditLine.Columns(
            rs.getObject("ts", OffsetDateTime.class).toInstant(),
            rs.getString("space"),
            rs.getString("airlock"),
            rs.getString("version"),
            rs.getString("revision"),
            rs.getString("event"),
            rs.getString("trace_id"),
            rs.getString("user_email"),
            rs.getString("client"),
            rs.getString("outcome"),
            rs.getString("reason"),
            rs.getString("key_id"),
            rs.getString("text_mode"),
            rs.getObject("figures_sourced", Integer.class),
            rs.getObject("figures_computed", Integer.class),
            rs.getObject("figures_unsourced", Integer.class),
            rs.getObject("figures_mismatch", Integer.class),
            rs.getObject("input_tokens", Integer.class),
            rs.getObject("output_tokens", Integer.class),
            rs.getObject("duration_ms", Long.class),
            rs.getString("model_id")),
        rs.getString("prev_hash"),
        rs.getString("hash"),
        rs.getString("body"));
  }
}
