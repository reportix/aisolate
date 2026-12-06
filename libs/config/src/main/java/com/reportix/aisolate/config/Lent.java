package com.reportix.aisolate.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a chat version lends, as both of its pods read it from lent.json at each request.
 *
 * <p>The controller writes the file into the version's lending Secret, and the kubelet swaps it
 * under the running pods when a lending is made, changed or withdrawn: so it is read at each
 * request and never cached, and no pod restarts for a lending. It holds each lending's hash, never
 * its secret. The file is the controller's or it lends nothing: no entry of a text the controller
 * did not write is believed, whatever the other entries hold.
 *
 * @param to the borrowing airlocks, in the file's order
 */
public record Lent(List<Entry> to) {

  /** The file's name in the version's lending directory ({@code AISOLATE_LENDING_DIR}). */
  public static final String FILE = "lent.json";

  /** What a version lends that lends nothing, or whose file is not the controller's. */
  public static final Lent NOTHING = new Lent(List.of());

  /** 32 bytes as base64url without padding, as the controller makes one: a header carries it. */
  private static final Pattern SECRET = Pattern.compile("[A-Za-z0-9_-]{43}");

  /** A hash as the controller writes it: lowercase hex alone. */
  private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-f]{64}");

  // A member written twice is no text the controller writes, and Jackson would believe its last
  // value. A second value after the object, a number of more than 1,000 digits, NaN, and nesting
  // past the limit, it refuses by default. Borrowed reads borrowed.json with it too, so that the
  // controller's two files are read alike.
  static final JsonMapper JSON =
      JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();

  public Lent {
    to = List.copyOf(to);
  }

  /**
   * One borrowing airlock: its space, its id, the tools lent to it, the hash of the lending's
   * secret.
   *
   * @param tools in the lending's order; empty lends no tool
   * @param secretSha256 the lowercase hex SHA-256 of the lending's secret
   */
  public record Entry(String space, String airlock, List<String> tools, String secretSha256) {
    public Entry {
      Objects.requireNonNull(space, "space");
      Objects.requireNonNull(airlock, "airlock");
      Objects.requireNonNull(secretSha256, "secretSha256");
      tools = List.copyOf(tools);
    }
  }

  /**
   * The file of that directory; {@link #NOTHING} for a null or blank directory and for any file
   * {@link #parse} refuses. Never throws.
   */
  public static Lent read(String dir) {
    String text = readText(dir, FILE);
    return text == null ? NOTHING : parse(text);
  }

  /**
   * The text of the file of that name in that directory, as both readers of the version's lending
   * directory read it ({@link #read}, {@link Borrowed#read}); null for a null or blank directory
   * and for a file that cannot be read. Never throws, never logs.
   */
  static String readText(String dir, String name) {
    // A blank directory would resolve the file against the pod's working directory
    if (dir == null || dir.isBlank()) {
      return null;
    }
    try {
      return Files.readString(Path.of(dir, name), StandardCharsets.UTF_8);
    } catch (IOException | InvalidPathException e) {
      // Absent, unreadable or not UTF-8: a file the pod cannot read lends nothing. The exception
      // is dropped, not logged, so that no part of the file, a secret among it, reaches a line.
      return null;
    }
  }

  /**
   * The file's text; {@link #NOTHING} unless it is the controller's: one JSON object whose {@code
   * to} is an array of entries, each with {@code space} and {@code airlock} strings that are not
   * empty, {@code tools} an array of strings and {@code secretSha256} 64 characters of {@code
   * 0-9a-f}, no airlock and no hash in two entries. A member it does not know is ignored, so a
   * newer controller's file still reads. Never throws.
   */
  public static Lent parse(String json) {
    if (json == null) {
      return NOTHING;
    }
    JsonNode file;
    try {
      file = JSON.readTree(json);
    } catch (JacksonException e) {
      // Not JSON, or not one value: dropped, not logged, as in read
      return NOTHING;
    }
    if (!file.isObject() || !file.path("to").isArray()) {
      return NOTHING;
    }
    List<Entry> entries = new ArrayList<>();
    Set<String> airlocks = new HashSet<>();
    Set<String> hashes = new HashSet<>();
    for (JsonNode item : file.path("to")) {
      Entry entry = entryOf(item);
      // Whole or nothing: an entry kept from a file that is not the controller's would be
      // believed. One entry an airlock and one a hash, so that what an airlock is lent, and who
      // holds a secret, never depends on which entry is read.
      if (entry == null || !airlocks.add(entry.airlock()) || !hashes.add(entry.secretSha256())) {
        return NOTHING;
      }
      entries.add(entry);
    }
    return new Lent(entries);
  }

  /**
   * The entry whose hash is this secret's; empty unless the text is a secret and exactly one entry
   * holds its hash.
   */
  public Optional<Entry> holderOf(String secret) {
    // The shape first, so that nothing but 43 characters of the alphabet is ever hashed: a letter
    // beyond ASCII would be hashed as ?, and two texts would share one hash.
    if (!isSecret(secret)) {
      return Optional.empty();
    }
    byte[] hash = sha256Hex(secret).getBytes(StandardCharsets.US_ASCII);
    Entry holder = null;
    int holders = 0;
    // Every entry compared in constant time, a match or not: how long the answer takes tells a
    // guess nothing of which entry, or how much of a hash, it came near.
    for (Entry entry : to) {
      if (MessageDigest.isEqual(hash, entry.secretSha256().getBytes(StandardCharsets.US_ASCII))) {
        holder = entry;
        holders++;
      }
    }
    // parse refuses a hash in two entries; a Lent built otherwise answers neither of two holders.
    return holders == 1 ? Optional.of(holder) : Optional.empty();
  }

  /** The entry of that borrowing airlock; empty for null and for an airlock nothing is lent to. */
  public Optional<Entry> lentTo(String borrowingAirlock) {
    return to.stream().filter(entry -> entry.airlock().equals(borrowingAirlock)).findFirst();
  }

  /** Whether the text is 43 characters of {@code A-Z a-z 0-9 - _}. */
  public static boolean isSecret(String text) {
    return text != null && SECRET.matcher(text).matches();
  }

  /** Lowercase hex SHA-256 of the text's ASCII bytes. */
  public static String sha256Hex(String secret) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256")
                  .digest(secret.getBytes(StandardCharsets.US_ASCII)));
    } catch (NoSuchAlgorithmException e) {
      // Every Java platform has SHA-256: this names the algorithm, never the text
      throw new IllegalStateException(e);
    }
  }

  /** The entry the item is, or null unless it is one as the controller writes it. */
  private static Entry entryOf(JsonNode item) {
    if (!item.isObject()) {
      return null;
    }
    JsonNode space = item.path("space");
    JsonNode airlock = item.path("airlock");
    JsonNode tools = item.path("tools");
    JsonNode hash = item.path("secretSha256");
    if (!isNonEmptyString(space)
        || !isNonEmptyString(airlock)
        || !tools.isArray()
        || !hash.isString()
        || !SHA256_HEX.matcher(hash.stringValue()).matches()) {
      return null;
    }
    List<String> names = new ArrayList<>();
    for (JsonNode tool : tools) {
      // A JSON string alone: Jackson's asString would read the number 7 as the tool "7"
      if (!tool.isString()) {
        return null;
      }
      names.add(tool.stringValue());
    }
    return new Entry(space.stringValue(), airlock.stringValue(), names, hash.stringValue());
  }

  /** The empty string exactly, never isBlank: what white space is differs in the Python reader. */
  private static boolean isNonEmptyString(JsonNode node) {
    return node.isString() && !node.stringValue().isEmpty();
  }
}
