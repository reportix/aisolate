package com.reportix.aisolate.airlock.support;

import com.reportix.aisolate.config.Lent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code conformance/cases/lending/lent-file.json}: the text of a lent.json the controller writes
 * for two borrowing airlocks, and their two lendings' secrets. The secrets are the base64url of
 * plain English sentences, no credentials.
 */
public final class LentFixture {

  /** The whole case file, its cases among it. */
  public static final JsonNode CASES = read();

  /** The lent.json text: workforce-cost of planning and budget-view of finance, each its hash. */
  public static final String TEXT = CASES.path("file").asString();

  /** workforce-cost's secret, whose hash {@link #TEXT} holds. */
  public static final String SECRET = CASES.path("secrets").path("workforce-cost").asString();

  /** budget-view's secret, whose hash {@link #TEXT} holds too. */
  public static final String OTHER_SECRET = CASES.path("secrets").path("budget-view").asString();

  /** A secret in form whose hash no entry holds: 'lending conformance secret no. 3'. */
  public static final String UNKNOWN_SECRET = "bGVuZGluZyBjb25mb3JtYW5jZSBzZWNyZXQgbm8uIDM";

  /** {@link #TEXT} as the directory's lent.json. */
  public static void write(Path dir) throws IOException {
    write(dir, TEXT);
  }

  /** That text as the directory's lent.json. */
  public static void write(Path dir, String text) throws IOException {
    Files.writeString(dir.resolve(Lent.FILE), text);
  }

  private static JsonNode read() {
    String cases = System.getProperty("aisolate.conformance.dir");
    if (cases == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return JsonMapper.builder()
        .build()
        .readTree(Path.of(cases, "lending", "lent-file.json").toFile());
  }

  private LentFixture() {}
}
