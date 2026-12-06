package com.reportix.aisolate.airlock.support;

import com.reportix.aisolate.airlock.domain.airlock.AirlockCatalog;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.DiscoveredAirlock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import tools.jackson.databind.JsonNode;

/**
 * The one version a conformance runner's pod serves, which each case sets: the case file's {@code
 * version}, with what the case replaces of it. Discovery lists nothing.
 */
public final class CaseCatalog implements AirlockCatalog {

  private final String revision;
  private final AtomicReference<AirlockDefinition> served = new AtomicReference<>();

  /**
   * @param revision the case file's version's revision
   */
  public CaseCatalog(String revision) {
    this.revision = revision;
  }

  /** From now on the pod serves this version alone. */
  public void serve(AirlockDefinition version) {
    served.set(version);
  }

  @Override
  public Optional<AirlockDefinition> findAirlock(String id, String version) {
    return Optional.ofNullable(served.get())
        .filter(found -> found.id().equals(id) && found.version().equals(version));
  }

  @Override
  public List<DiscoveredAirlock> listAirlocks() {
    return List.of();
  }

  @Override
  public List<AirlockDefinition> served() {
    return Optional.ofNullable(served.get()).stream().toList();
  }

  @Override
  public String revision() {
    return revision;
  }

  /**
   * The case file's version, with the case's {@code toolCallers}, {@code testers} (which make it a
   * draft) or {@code tools} in the place of its own.
   *
   * @param version the file's {@code version}: {@code space}, {@code airlock}, {@code version},
   *     {@code revision}, {@code roles}, {@code callers}, {@code clients}, {@code toolCallers},
   *     {@code tools}
   */
  public static AirlockDefinition definition(JsonNode version, JsonNode c) {
    return new AirlockDefinition(
        version.path("airlock").asString(),
        version.path("version").asString(),
        "",
        version.path("revision").asString(),
        version.path("space").asString(),
        version.path("airlock").asString(),
        new AirlockDocument.Access(
            strings(version.path("roles")),
            strings(version.path("callers")),
            strings(version.path("clients")),
            strings(c.has("toolCallers") ? c.path("toolCallers") : version.path("toolCallers"))),
        "granite",
        strings(c.has("tools") ? c.path("tools") : version.path("tools")),
        List.of(),
        List.of(),
        "",
        TestAirlocks.NO_HANDLERS,
        false,
        c.has("testers") ? strings(c.path("testers")) : null,
        null);
  }

  /** A JSON array's items, as text. */
  public static List<String> strings(JsonNode list) {
    List<String> strings = new ArrayList<>();
    list.forEach(item -> strings.add(item.asString()));
    return strings;
  }
}
