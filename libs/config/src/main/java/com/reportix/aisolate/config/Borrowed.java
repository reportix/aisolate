package com.reportix.aisolate.config;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/**
 * What a chat version's airlock borrows, as its pod reads it from borrowed.json at each exchange.
 *
 * <p>The controller writes the file into the version's lending Secret beside {@code lent.json}, and
 * the kubelet swaps it under the running pod when a lending to the airlock is made, moved or
 * withdrawn: so it is read at each exchange and never cached. It holds each lending's secret, which
 * the pod sends to the lending pod's address alone, and each lending version's kind, an airlock or
 * a connector, which the pod takes from this file and never from what a lender answers. The file is
 * the controller's or it lends nothing: no entry of a text the controller did not write is
 * believed, whatever the other entries hold. Above all an entry whose url is not the address its
 * own fields give is no entry the controller wrote, and the person's token would go wherever it
 * named.
 *
 * @param lendings the lendings to this airlock, in the file's order
 */
public record Borrowed(List<Entry> lendings) {

  /** The file's name in the version's lending directory ({@code AISOLATE_LENDING_DIR}). */
  public static final String FILE = "borrowed.json";

  /** What an airlock borrows that borrows nothing, or whose file is not the controller's. */
  public static final Borrowed NOTHING = new Borrowed(List.of());

  /** The kind of a lending version that is a chat version's airlock. */
  public static final String AIRLOCK = "airlock";

  /** The kind of a lending version that is a connector, which relays to an outside tool server. */
  public static final String CONNECTOR = "connector";

  /** Every kind the controller writes, and so the only ones read. */
  private static final Set<String> KINDS = Set.of(AIRLOCK, CONNECTOR);

  /**
   * The port of every chat version's airlock pod that serves its lending entry, and nothing else.
   */
  private static final int LENDING_PORT = 8082;

  public Borrowed {
    lendings = List.copyOf(lendings);
  }

  /**
   * One lending to this airlock: the lending version, its kind, its entry's address, the secret,
   * the tools.
   *
   * @param space the lending airlock's space
   * @param airlock the lending airlock's id
   * @param version the label of the lending version, whose airlock pod answers
   * @param kind {@link #AIRLOCK} or {@link #CONNECTOR}: what the lending version is, as the
   *     controller wrote it from that version's document. The pod takes it from here alone, never
   *     from what the lender answers
   * @param url {@link #address} of the space, the airlock and the version
   * @param secret the text the pod sends in {@code AIsolate-Lending}
   * @param tools those lent, in the file's order; empty lends no tool
   */
  public record Entry(
      String space,
      String airlock,
      String version,
      String kind,
      String url,
      String secret,
      List<String> tools) {
    public Entry {
      Objects.requireNonNull(space, "space");
      Objects.requireNonNull(airlock, "airlock");
      Objects.requireNonNull(version, "version");
      Objects.requireNonNull(kind, "kind");
      Objects.requireNonNull(url, "url");
      Objects.requireNonNull(secret, "secret");
      tools = List.copyOf(tools);
    }

    /** Whether the lending version is a connector. */
    public boolean connector() {
      return CONNECTOR.equals(kind);
    }

    /** Without the secret: an entry logged or in an exception's message must not carry it. */
    @Override
    public String toString() {
      return "Entry[space="
          + space
          + ", airlock="
          + airlock
          + ", version="
          + version
          + ", kind="
          + kind
          + ", url="
          + url
          + ", tools="
          + tools
          + "]";
    }
  }

  /**
   * The file of that directory; {@link #NOTHING} for a null or blank directory and for any file
   * {@link #parse} refuses. Never throws.
   */
  public static Borrowed read(String dir) {
    // Read as lent.json is read, from the same directory, by the one reader of both files
    String text = Lent.readText(dir, FILE);
    return text == null ? NOTHING : parse(text);
  }

  /**
   * The file's text; {@link #NOTHING} unless it is the controller's: one JSON object whose {@code
   * from} is an array of entries, each with {@code space} and {@code airlock} ids ({@link
   * Names#SLUG}), {@code version} a version's label ({@link Names#VERSION_LABEL}), {@code kind}
   * exactly {@link #AIRLOCK} or {@link #CONNECTOR}, {@code url} exactly the {@link #address} of the
   * space, the airlock and the version, {@code secret} a secret ({@link Lent#isSecret}) and {@code
   * tools} an array of strings that are not empty, no airlock in two entries. It is read as {@link
   * Lent#parse} reads lent.json. A member it does not know is ignored, so a newer controller's file
   * still reads. Never throws, never logs.
   */
  public static Borrowed parse(String json) {
    if (json == null) {
      return NOTHING;
    }
    JsonNode file;
    try {
      file = Lent.JSON.readTree(json);
    } catch (JacksonException e) {
      // Not JSON, or not one value: dropped, not logged, as in read
      return NOTHING;
    }
    if (!file.isObject() || !file.path("from").isArray()) {
      return NOTHING;
    }
    List<Entry> entries = new ArrayList<>();
    Set<String> airlocks = new HashSet<>();
    for (JsonNode item : file.path("from")) {
      Entry entry = entryOf(item);
      // Whole or nothing: an entry kept from a file that is not the controller's would be
      // believed. One entry an airlock, so that where a borrowed tool's call goes, and with which
      // secret, never depends on which entry is read.
      if (entry == null || !airlocks.add(entry.airlock())) {
        return NOTHING;
      }
      entries.add(entry);
    }
    return new Borrowed(entries);
  }

  /**
   * The entry of that lending airlock; empty for null and an airlock that lends this one nothing.
   */
  public Optional<Entry> lending(String lendingAirlock) {
    return lendings.stream().filter(entry -> entry.airlock().equals(lendingAirlock)).findFirst();
  }

  /**
   * {@code http://<space>-<airlock>-<version>-airlock:8082/lending/mcp}: the lending version's
   * airlock pod, by the name of its Service, on its lending port, at its lending entry. The
   * controller writes it as each entry's url, so the address has one definition.
   */
  public static String address(String space, String airlock, String version) {
    return "http://"
        + space
        + "-"
        + airlock
        + "-"
        + version
        + "-airlock:"
        + LENDING_PORT
        + "/lending/mcp";
  }

  /** The entry the item is, or null unless it is one as the controller writes it. */
  private static Entry entryOf(JsonNode item) {
    if (!item.isObject()) {
      return null;
    }
    JsonNode space = item.path("space");
    JsonNode airlock = item.path("airlock");
    JsonNode version = item.path("version");
    JsonNode kind = item.path("kind");
    JsonNode url = item.path("url");
    JsonNode secret = item.path("secret");
    JsonNode tools = item.path("tools");
    // The ids and the label first: the address is made of them, and a dot or a slash in one would
    // make it, and so a url equal to it, name another host
    if (!matches(space, Names.SLUG)
        || !matches(airlock, Names.SLUG)
        || !matches(version, Names.VERSION_LABEL)) {
      return null;
    }
    String address = address(space.stringValue(), airlock.stringValue(), version.stringValue());
    // JSON strings alone: Jackson's asString would read a number of 43 digits as a secret. The
    // kind exactly, in its case: it is the controller's word on what lends, and a file without it,
    // written before it was, tells nothing of the lender
    if (!kind.isString()
        || !KINDS.contains(kind.stringValue())
        || !url.isString()
        || !url.stringValue().equals(address)
        || !secret.isString()
        || !Lent.isSecret(secret.stringValue())
        || !tools.isArray()) {
      return null;
    }
    List<String> names = new ArrayList<>();
    for (JsonNode tool : tools) {
      // The empty string exactly, never isBlank: what white space is differs in the Python reader
      if (!tool.isString() || tool.stringValue().isEmpty()) {
        return null;
      }
      names.add(tool.stringValue());
    }
    return new Entry(
        space.stringValue(),
        airlock.stringValue(),
        version.stringValue(),
        kind.stringValue(),
        url.stringValue(),
        secret.stringValue(),
        names);
  }

  /** A JSON string the pattern takes whole. */
  private static boolean matches(JsonNode node, Pattern pattern) {
    return node.isString() && pattern.matcher(node.stringValue()).matches();
  }
}
