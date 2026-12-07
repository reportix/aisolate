package com.reportix.aisolate.backend.domain.airlock;

import com.fasterxml.jackson.annotation.JsonValue;
import com.reportix.aisolate.backend.domain.Creator;
import com.reportix.aisolate.backend.domain.deploy.JarInspector;
import com.reportix.aisolate.config.AirlockVersionDocument;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The {@code airlock_versions} table, each row read with its airlock's space. A version is saved in
 * place; {@code revision} counts its saves. Its code is the jar the last deploy brought: the bytes
 * stay in {@code airlock_version_code} in chunks, read only when a pod fetches them; what the jar
 * holds is read with the row. A version built in the AIsolate UI has no code of its own and records
 * what {@link Built} holds instead.
 */
@Repository
@RequiredArgsConstructor
public class AirlockVersionRepository {

  /**
   * One stored version, with the space of its airlock.
   *
   * @param jar what its code holds; null before the first deploy, and on a built version always
   * @param opened a developer opened it for building
   * @param built what a version built in the AIsolate UI records; null on a developer's version
   */
  public record Row(
      String airlockId,
      String spaceId,
      String version,
      String description,
      int revision,
      String createdBy,
      String createdByName,
      OffsetDateTime createdAt,
      OffsetDateTime updatedAt,
      JsonNode definition,
      JarInspector.Contents jar,
      boolean opened,
      Built built) {

    /** Its resource's name, unique across the install. */
    public String name() {
      return airlockId + "-" + version;
    }

    /** How messages and logs name it: {@code hr-contracts/v1}. */
    public String label() {
      return airlockId + "/" + version;
    }
  }

  /**
   * What a version built in the AIsolate UI records. It has no code of its own: it follows the
   * opened version {@code from}, whose current code it runs.
   *
   * @param from the opened version of the same airlock it was built from
   * @param by its builder's e-mail, lower-cased as {@code Emails.lower} does
   * @param testers who may ask it while it is a draft, lower-cased the same way; null once
   *     published
   * @param invalidReason why it no longer fits the opened version's code; null while it fits
   * @param publicationNote what its builder wrote when asking to publish it
   * @param reviewNote what the reviewer wrote when refusing that
   * @param runningSince when it was built, restarted or refused: where its idle days count from
   */
  public record Built(
      String from,
      String by,
      State state,
      List<String> testers,
      String invalidReason,
      String publicationNote,
      String reviewNote,
      Instant runningSince) {

    public enum State {
      DRAFT,
      AWAITING_APPROVAL,
      PUBLISHED,
      STOPPED,
      WITHDRAWN;

      /** The word the row holds and the API answers: the design's name for the state. */
      @JsonValue
      public String stored() {
        return name().toLowerCase(Locale.ROOT);
      }

      /**
       * The state the design calls {@code stored}, as a row holds it and a request names it; none
       * for any other word, a constant's name and another case included.
       */
      public static Optional<State> of(String stored) {
        return Arrays.stream(values()).filter(state -> state.stored().equals(stored)).findFirst();
      }
    }

    /**
     * Whether it runs: only a version that runs has a document and is served its code. A stopped, a
     * withdrawn and an Invalid version run nothing.
     */
    public boolean runs() {
      return invalidReason == null
          && (state == State.DRAFT || state == State.AWAITING_APPROVAL || state == State.PUBLISHED);
    }

    /** Whether only its testers may ask it: its document carries {@code draft.testers}. */
    public boolean isDraft() {
      return state == State.DRAFT || state == State.AWAITING_APPROVAL;
    }
  }

  /** The code a deploy brings: the jar on disk and what it holds. */
  public record Code(Path file, JarInspector.Contents contents) {}

  /** Postgres sends a bytea whole: chunks keep each row, and what reads one, small. */
  static final int CHUNK = 1024 * 1024;

  /** What {@link #readRow} reads, of {@code airlock_versions v} and its airlock {@code a}. */
  private static final String COLUMNS =
      "v.airlock_id, a.space_id, v.version, v.description, v.revision, v.created_by,"
          + " v.created_by_name, v.created_at, v.updated_at, v.definition::text AS definition,"
          + " v.jar_digest, v.jar_size, v.jar_tools::text AS jar_tools, v.jar_handlers::text AS"
          + " jar_handlers, v.jar_rules::text AS jar_rules, v.jar_language, v.opened, v.built_from,"
          + " v.built_by, v.state, v.testers::text AS testers, v.invalid_reason,"
          + " v.publication_note, v.review_note, v.running_since";

  private static final String SELECT =
      "SELECT " + COLUMNS + " FROM airlock_versions v JOIN airlocks a ON a.id = v.airlock_id";

  private static final TypeReference<List<JarInspector.Tool>> TOOLS = new TypeReference<>() {};
  private static final TypeReference<List<JarInspector.Handler>> HANDLERS =
      new TypeReference<>() {};
  private static final TypeReference<List<JarInspector.RuleSet>> RULES = new TypeReference<>() {};
  private static final TypeReference<List<String>> EMAILS = new TypeReference<>() {};

  private final JdbcClient db;
  private final JsonMapper json;

  /** The versions of one airlock, by name, digit runs as numbers. */
  public List<Row> list(String airlockId) {
    return db
        .sql(SELECT + " WHERE v.airlock_id = ?")
        .param(airlockId)
        .query(this::readRow)
        .list()
        .stream()
        .sorted(Comparator.comparing(Row::version, AirlockVersionDocument.VERSION_ORDER))
        .toList();
  }

  public Optional<Row> find(String airlockId, String version) {
    return db.sql(SELECT + " WHERE v.airlock_id = ? AND v.version = ?")
        .params(airlockId, version)
        .query(this::readRow)
        .optional();
  }

  /** {@link #find}, the row locked until the caller's transaction ends. */
  public Optional<Row> lock(String airlockId, String version) {
    return db.sql(SELECT + " WHERE v.airlock_id = ? AND v.version = ? FOR NO KEY UPDATE OF v")
        .params(airlockId, version)
        .query(this::readRow)
        .optional();
  }

  /** Every version of the space's airlocks, by airlock and name: what the cluster sync applies. */
  public List<Row> listInSpace(String spaceId) {
    return db.sql(SELECT + " WHERE a.space_id = ? ORDER BY v.airlock_id, v.version")
        .param(spaceId)
        .query(this::readRow)
        .list();
  }

  /**
   * The version of an airlock other than {@code airlockId} already named {@code name} in full: both
   * slugs allow dashes, so {@code hr-assistant}/{@code eu-v1} and {@code hr-assistant-eu}/{@code
   * v1} are one resource name. Any space: the names share a namespace.
   */
  public Optional<Row> findByFullName(String name, String airlockId) {
    return db.sql(
            SELECT + " WHERE v.airlock_id || '-' || v.version = ? AND v.airlock_id <> ? LIMIT 1")
        .params(name, airlockId)
        .query(this::readRow)
        .optional();
  }

  /** The version whose cluster objects are named {@code <space>-<airlock>-<version>-…}. */
  public Optional<Row> findByClusterName(String name) {
    return db.sql(
            SELECT + " WHERE a.space_id || '-' || v.airlock_id || '-' || v.version = ? LIMIT 1")
        .param(name)
        .query(this::readRow)
        .optional();
  }

  /**
   * A new version at revision 1, with its code when a deploy brings one.
   *
   * @param code null for a version saved in the AIsolate UI
   */
  public Row insert(String airlockId, VersionFormDTO form, Code code, Creator creator) {
    db.sql(
            "INSERT INTO airlock_versions (airlock_id, version, description, definition,"
                + " created_by, created_by_name) VALUES (?, ?, ?, ?::jsonb, ?, ?)")
        .params(
            airlockId,
            form.version(),
            form.description(),
            form.toDefinitionJson(json),
            creator.username(),
            creator.name())
        .update();
    if (code != null) {
      storeCode(airlockId, form.version(), code);
    }
    return find(airlockId, form.version()).orElseThrow();
  }

  /**
   * Saves the version in place; the revision counts the save.
   *
   * @param code null keeps the code it has
   */
  public Row update(String airlockId, VersionFormDTO form, Code code) {
    int updated =
        db.sql(
                "UPDATE airlock_versions SET description = ?, definition = ?::jsonb, revision ="
                    + " revision + 1, updated_at = now() WHERE airlock_id = ? AND version = ?")
            .params(form.description(), form.toDefinitionJson(json), airlockId, form.version())
            .update();
    if (updated != 1) {
      throw new AirlockNotFoundException(airlockId + "/" + form.version(), "unknown version");
    }
    if (code != null) {
      storeCode(airlockId, form.version(), code);
    }
    return find(airlockId, form.version()).orElseThrow();
  }

  /**
   * A new built version at revision 1: a draft that runs from now, with no code of its own.
   *
   * @param definition its name and description, and what its builder decides: the model, the prompt
   *     and the tools; no handler and no model of its own
   * @param from the opened version it follows
   * @param by its builder's e-mail, lower-cased as {@code Emails.lower} does
   * @param testers who may ask it while it is a draft, lower-cased the same way, its builder first
   */
  public Row insertBuilt(
      String airlockId,
      VersionFormDTO definition,
      String from,
      String by,
      List<String> testers,
      Creator creator) {
    db.sql(
            "INSERT INTO airlock_versions (airlock_id, version, description, definition,"
                + " created_by, created_by_name, built_from, built_by, state, testers,"
                + " running_since) VALUES (?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?::jsonb, now())")
        .params(
            airlockId,
            definition.version(),
            definition.description(),
            definition.toDefinitionJson(json),
            creator.username(),
            creator.name(),
            from,
            by,
            Built.State.DRAFT.stored(),
            json.writeValueAsString(testers))
        .update();
    return find(airlockId, definition.version()).orElseThrow();
  }

  /**
   * Saves a built version in place; the revision counts the save. What is saved fits the version it
   * follows, so whatever reason it was Invalid for goes with the save. Its state, its builder and
   * the version it follows stay.
   */
  public Row updateBuilt(String airlockId, VersionFormDTO definition, List<String> testers) {
    int updated =
        db.sql(
                "UPDATE airlock_versions SET description = ?, definition = ?::jsonb, testers ="
                    + " ?::jsonb, invalid_reason = NULL, revision = revision + 1, updated_at ="
                    + " now() WHERE airlock_id = ? AND version = ? AND built_from IS NOT NULL")
            .params(
                definition.description(),
                definition.toDefinitionJson(json),
                json.writeValueAsString(testers),
                airlockId,
                definition.version())
            .update();
    if (updated != 1) {
      throw new AirlockNotFoundException(airlockId + "/" + definition.version(), "unknown version");
    }
    return find(airlockId, definition.version()).orElseThrow();
  }

  /**
   * The versions built in the space, by airlock, then by name, digit runs as numbers. A null
   * argument admits any value. An e-mail is compared as stored: the caller folds it as the rows'
   * were.
   *
   * @param airlockId the built versions of this airlock alone
   * @param state those in this state alone
   * @param builtBy this builder's alone
   */
  public List<Row> listBuilt(String spaceId, String airlockId, Built.State state, String builtBy) {
    StringBuilder where = new StringBuilder(" WHERE a.space_id = ? AND v.built_from IS NOT NULL");
    List<Object> params = new ArrayList<>(List.of(spaceId));
    if (airlockId != null) {
      where.append(" AND v.airlock_id = ?");
      params.add(airlockId);
    }
    if (state != null) {
      where.append(" AND v.state = ?");
      params.add(state.stored());
    }
    if (builtBy != null) {
      where.append(" AND v.built_by = ?");
      params.add(builtBy);
    }
    return db.sql(SELECT + where).params(params).query(this::readRow).list().stream()
        .sorted(
            Comparator.comparing(Row::airlockId)
                .thenComparing(Row::version, AirlockVersionDocument.VERSION_ORDER))
        .toList();
  }

  /**
   * The versions built from {@code from} that are a draft, await approval or are published, by
   * name, each row locked until the caller's transaction ends: what a save of the version they
   * follow re-checks. One marked Invalid is among them, since the save may repair it; a stopped and
   * a withdrawn one are not, since no save of another version changes what they are.
   *
   * @param from a version of the airlock, whose own row the caller holds already: a draft's save
   *     takes the two in the same order
   */
  public List<Row> lockBuiltFrom(String airlockId, String from) {
    return db.sql(
            SELECT
                + " WHERE v.airlock_id = ? AND v.built_from = ? AND v.state IN (?, ?, ?) ORDER BY"
                + " v.version FOR NO KEY UPDATE OF v")
        .params(
            airlockId,
            from,
            Built.State.DRAFT.stored(),
            Built.State.AWAITING_APPROVAL.stored(),
            Built.State.PUBLISHED.stored())
        .query(this::readRow)
        .list();
  }

  /**
   * Every developer's version of the install, the versions a built one may follow, by airlock and
   * name, each row locked until the caller's transaction ends: the reset's lock after the airlocks'
   * and before the built versions', as a draft's save and a restart lock the version followed
   * before the built one ({@code SpaceService#deleteAll}). {@code FOR UPDATE} is the lock the
   * delete that follows takes, so the reset needs no upgrade. No version is built from one
   * meanwhile: the names lock, taken first, keeps every build out.
   */
  public void lockNotBuilt() {
    db.sql(
            "SELECT airlock_id FROM airlock_versions WHERE built_from IS NULL ORDER BY airlock_id,"
                + " version FOR UPDATE")
        .query()
        .listOfRows();
  }

  /**
   * Every built version of the install that is not withdrawn, by airlock and name, each row locked
   * until the caller's transaction ends, as the delete that follows would lock it: what the spaces'
   * reset ends. A step that withdraws one at the same moment is waited for, and the row judged as
   * it left it.
   */
  public List<Row> lockBuiltNotWithdrawn() {
    return db.sql(
            SELECT
                + " WHERE v.built_from IS NOT NULL AND v.state <> ? ORDER BY v.airlock_id,"
                + " v.version FOR UPDATE OF v")
        .param(Built.State.WITHDRAWN.stored())
        .query(this::readRow)
        .list();
  }

  /**
   * Marks a built version Invalid, or as fitting the version it follows again. No save: {@code
   * revision} and {@code updated_at} stay, so the page its builder read before still saves.
   *
   * @param reason why it no longer fits; null when it fits again
   */
  public void setInvalidReason(String airlockId, String version, String reason) {
    int updated =
        db.sql(
                "UPDATE airlock_versions SET invalid_reason = ? WHERE airlock_id = ? AND version ="
                    + " ? AND built_from IS NOT NULL")
            .params(reason, airlockId, version)
            .update();
    if (updated != 1) {
      throw new AirlockNotFoundException(airlockId + "/" + version, "unknown version");
    }
  }

  /**
   * Moves a built version to {@code state}, with what entering it means (C3): a draft runs from
   * now, where its idle days count from, and a published version has no testers any more. Its notes
   * and whatever reason it is Invalid for stay. No save: {@code revision} and {@code updated_at}
   * stay, since what its builder decided is unchanged.
   */
  public void setState(String airlockId, String version, Built.State state) {
    int updated =
        db.sql(
                "UPDATE airlock_versions SET state = ?, running_since = CASE WHEN ? THEN now()"
                    + " ELSE running_since END, testers = CASE WHEN ? THEN NULL ELSE testers END"
                    + " WHERE airlock_id = ? AND version = ? AND built_from IS NOT NULL")
            .params(
                state.stored(),
                state == Built.State.DRAFT,
                state == Built.State.PUBLISHED,
                airlockId,
                version)
            .update();
    if (updated != 1) {
      throw new AirlockNotFoundException(airlockId + "/" + version, "unknown version");
    }
  }

  /**
   * The notes of a built version's publication request. No save, as {@link #setState}.
   *
   * @param publicationNote what its builder wrote asking to publish it; null for none
   * @param reviewNote what a reviewer wrote refusing that; null for none
   */
  public void setNotes(
      String airlockId, String version, String publicationNote, String reviewNote) {
    int updated =
        db.sql(
                "UPDATE airlock_versions SET publication_note = ?, review_note = ? WHERE"
                    + " airlock_id = ? AND version = ? AND built_from IS NOT NULL")
            .params(publicationNote, reviewNote, airlockId, version)
            .update();
    if (updated != 1) {
      throw new AirlockNotFoundException(airlockId + "/" + version, "unknown version");
    }
  }

  /**
   * How many built versions of the airlock are published, Invalid or not: what {@code
   * platform.builder.maxPublished} bounds. A developer's version has no state and is none of them.
   */
  public int countPublished(String airlockId) {
    return db.sql("SELECT count(*) FROM airlock_versions WHERE airlock_id = ? AND state = ?")
        .params(airlockId, Built.State.PUBLISHED.stored())
        .query(Integer.class)
        .single();
  }

  /**
   * How many drafts the builder runs in the space: their versions there in the state {@code draft}
   * or {@code awaiting_approval}. One that is Invalid counts too, though it runs nothing until it
   * is repaired: left out, a repair would carry its builder past the limit this count is held to.
   *
   * @param builtBy the builder's e-mail as the rows store it
   */
  public int countRunningDrafts(String spaceId, String builtBy) {
    return db.sql(
            "SELECT count(*) FROM airlock_versions v JOIN airlocks a ON a.id = v.airlock_id WHERE"
                + " a.space_id = ? AND v.built_by = ? AND v.state IN (?, ?)")
        .params(
            spaceId, builtBy, Built.State.DRAFT.stored(), Built.State.AWAITING_APPROVAL.stored())
        .query(Integer.class)
        .single();
  }

  /**
   * Stops every draft idle since before {@code cutoff} and returns them, stopped: those in the
   * state {@code draft}, Invalid or not, that started running, and were last used, before it. A
   * request awaiting approval is not judged (R8). A use is an {@code exchange} line of the version
   * in its space, or a {@code tool_call} line, a call of its tools through its door, which asks it
   * nothing but is someone using it all the same; each is dated by when it happened ({@code ts}). A
   * {@code refusal} is no use.
   *
   * <p>Only a draft running since before the cutoff is a candidate, and a candidate is idle when no
   * use of it happened since. The trail is searched from a day before the cutoff on, by when it
   * received a line ({@code received_at}, its partition key), so its months older than that are
   * never read: a line happens before it is received, and the day covers a pod whose clock runs
   * ahead. The search stops at the first line it finds.
   *
   * <p>A cutoff before the epoch stops nothing, and no statement runs: no draft ran and no line was
   * written that long ago, and a cutoff far enough back is no time PostgreSQL holds.
   *
   * <p>One statement, which locks every row it stops, in the order of their airlock and name, the
   * order a save of the version they follow locks them in. So a step under way on a draft is waited
   * for, and the draft judged as that step left it; and of two backends that judge at once, the
   * second finds stopped what the first stopped, and returns it no more. Only built rows are
   * locked, the last rows every step locks.
   */
  public List<Row> stopIdle(Instant cutoff) {
    if (cutoff.isBefore(Instant.EPOCH)) {
      return List.of();
    }
    Instant searchedFrom = cutoff.minus(Duration.ofDays(1));
    return db.sql(
            "WITH idle AS MATERIALIZED (SELECT v.airlock_id, v.version FROM airlock_versions v"
                + " JOIN airlocks a ON a.id = v.airlock_id WHERE v.state = ? AND v.running_since"
                + " < ? AND NOT EXISTS (SELECT 1 FROM audit_events e WHERE e.space = a.space_id"
                + " AND e.airlock = v.airlock_id AND e.version = v.version AND e.event IN"
                + " ('exchange', 'tool_call') AND e.received_at >= ? AND e.ts >= ?) ORDER BY"
                + " v.airlock_id, v.version FOR NO KEY UPDATE OF v) UPDATE airlock_versions v SET"
                + " state = ? FROM idle, airlocks a WHERE v.airlock_id = idle.airlock_id AND"
                + " v.version = idle.version AND a.id = v.airlock_id RETURNING "
                + COLUMNS)
        .params(
            Built.State.DRAFT.stored(),
            Timestamp.from(cutoff),
            Timestamp.from(searchedFrom),
            Timestamp.from(cutoff),
            Built.State.STOPPED.stored())
        .query(this::readRow)
        .list();
  }

  /**
   * Opens the version for building, or closes it. No save: {@code revision} and {@code updated_at}
   * stay, so a page read before the switch still saves.
   */
  public void setOpened(String airlockId, String version, boolean opened) {
    int updated =
        db.sql("UPDATE airlock_versions SET opened = ? WHERE airlock_id = ? AND version = ?")
            .params(opened, airlockId, version)
            .update();
    if (updated != 1) {
      throw new AirlockNotFoundException(airlockId + "/" + version, "unknown version");
    }
  }

  /**
   * The version's code bytes into {@code out}, a chunk at a time, each its own query: a slow pod
   * holds no connection. A deploy in between mixes two codes; the pod's digest check refuses that.
   */
  public void streamCode(String airlockId, String version, OutputStream out) throws IOException {
    for (int seq = 0; ; seq++) {
      Optional<byte[]> chunk =
          db.sql(
                  "SELECT bytes FROM airlock_version_code WHERE airlock_id = ? AND version = ? AND"
                      + " seq = ?")
              .params(airlockId, version, seq)
              .query(byte[].class)
              .optional();
      if (chunk.isEmpty()) {
        return;
      }
      out.write(chunk.get());
    }
  }

  /** The code goes with the rows: {@code airlock_version_code} cascades. */
  public int deleteAll() {
    return db.sql("DELETE FROM airlock_versions").update();
  }

  /** In the caller's transaction: the old chunks go with the save. */
  private void storeCode(String airlockId, String version, Code code) {
    JarInspector.Contents contents = code.contents();
    db.sql("DELETE FROM airlock_version_code WHERE airlock_id = ? AND version = ?")
        .params(airlockId, version)
        .update();
    try (InputStream in = Files.newInputStream(code.file())) {
      for (int seq = 0; ; seq++) {
        byte[] chunk = in.readNBytes(CHUNK);
        if (chunk.length == 0) {
          break;
        }
        db.sql(
                "INSERT INTO airlock_version_code (airlock_id, version, seq, bytes) VALUES (?, ?,"
                    + " ?, ?)")
            .params(airlockId, version, seq, chunk)
            .update();
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    db.sql(
            "UPDATE airlock_versions SET jar_digest = ?, jar_size = ?, jar_tools = ?::jsonb,"
                + " jar_handlers = ?::jsonb, jar_rules = ?::jsonb, jar_language = ? WHERE"
                + " airlock_id = ? AND version = ?")
        .params(
            contents.digest(),
            contents.size(),
            json.writeValueAsString(contents.tools()),
            json.writeValueAsString(contents.handlers()),
            json.writeValueAsString(contents.ruleSets()),
            contents.language(),
            airlockId,
            version)
        .update();
  }

  private Row readRow(ResultSet rs, int i) throws SQLException {
    String digest = rs.getString("jar_digest");
    return new Row(
        rs.getString("airlock_id"),
        rs.getString("space_id"),
        rs.getString("version"),
        rs.getString("description"),
        rs.getInt("revision"),
        rs.getString("created_by"),
        rs.getString("created_by_name"),
        rs.getObject("created_at", OffsetDateTime.class),
        rs.getObject("updated_at", OffsetDateTime.class),
        json.readTree(rs.getString("definition")),
        digest == null
            ? null
            : new JarInspector.Contents(
                digest,
                rs.getLong("jar_size"),
                json.readValue(rs.getString("jar_tools"), TOOLS),
                json.readValue(rs.getString("jar_handlers"), HANDLERS),
                json.readValue(rs.getString("jar_rules"), RULES),
                rs.getString("jar_language")),
        rs.getBoolean("opened"),
        readBuilt(rs));
  }

  /** The row's built half, which is whole or absent (the constraint built_version_whole). */
  private Built readBuilt(ResultSet rs) throws SQLException {
    String from = rs.getString("built_from");
    if (from == null) {
      return null;
    }
    String testers = rs.getString("testers");
    OffsetDateTime runningSince = rs.getObject("running_since", OffsetDateTime.class);
    return new Built(
        from,
        rs.getString("built_by"),
        Built.State.of(rs.getString("state")).orElseThrow(),
        testers == null ? null : json.readValue(testers, EMAILS),
        rs.getString("invalid_reason"),
        rs.getString("publication_note"),
        rs.getString("review_note"),
        runningSince == null ? null : runningSince.toInstant());
  }
}
