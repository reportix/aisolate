package com.reportix.aisolate.backend.domain.builder;

import com.reportix.aisolate.backend.domain.airlock.Airlock;
import com.reportix.aisolate.backend.domain.airlock.AirlockNotFoundException;
import com.reportix.aisolate.backend.domain.airlock.AirlockRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockService;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersion;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.airlock.InvalidFormException;
import com.reportix.aisolate.backend.domain.airlock.VersionFormDTO;
import com.reportix.aisolate.backend.domain.builder.VersionEvents.Action;
import com.reportix.aisolate.backend.domain.deploy.JarInspector;
import com.reportix.aisolate.backend.domain.global.GlobalRepository;
import com.reportix.aisolate.backend.domain.space.Space;
import com.reportix.aisolate.backend.domain.space.SpaceRepository;
import com.reportix.aisolate.backend.infrastructure.builder.BuilderProperties;
import com.reportix.aisolate.backend.infrastructure.security.Access;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.GlobalDocument;
import com.reportix.aisolate.config.Llm;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.databind.json.JsonMapper;

/**
 * Building versions from those a developer opened: the switch that opens a version for building,
 * and what an opened version offers the builders of its space. Every step is recorded in {@link
 * VersionEvents} in the transaction that takes it.
 */
@Service
@RequiredArgsConstructor
public class BuildService {

  private final SpaceRepository spaces;
  private final AirlockRepository airlocks;
  private final AirlockVersionRepository versions;
  private final GlobalRepository globals;
  private final AirlockService airlockService;
  private final VersionEvents events;
  private final Access access;
  private final BuilderProperties properties;
  private final TransactionOperations transactions;
  private final JsonMapper json;

  /**
   * Opens the version for building, or closes it, with its record in one transaction. A version
   * already as asked stays as it is and nothing is recorded. Closing stops new builds from it;
   * versions built from it keep running. The switch is no save and no part of any document: the
   * version keeps its revision and {@code updated_at}, and nothing is applied to the cluster.
   *
   * @throws AirlockNotFoundException the airlock is not in the space, or has no such version
   * @throws InvalidFormException it cannot be opened ({@link BuildRules#openProblems})
   */
  public AirlockVersion setOpened(
      String spaceId, String airlockId, String version, boolean opened) {
    airlocks.require(spaceId, airlockId);
    transactions.executeWithoutResult(status -> {
      Row row =
          versions
              .lock(airlockId, version)
              .orElseThrow(
                  () -> new AirlockNotFoundException(airlockId + "/" + version, "unknown version"));
      if (row.opened() == opened) {
        return;
      }
      if (opened) {
        List<String> problems = BuildRules.openProblems(row);
        if (!problems.isEmpty()) {
          throw new InvalidFormException(problems);
        }
      }
      versions.setOpened(airlockId, version, opened);
      events.record(
          access.actor(),
          opened ? Action.OPENED : Action.CLOSED,
          spaceId,
          airlockId,
          version,
          null,
          null);
    });
    return airlockService.findVersion(spaceId, airlockId, version);
  }

  /** The versions opened for building in the space, by airlock, then by version name. */
  public List<OpenedVersionDTO> listOpened(String spaceId) {
    Space space = spaces.require(spaceId);
    // The versions first: an airlock outlives its versions, so each one read has its airlock.
    List<Row> opened = versions.listInSpace(spaceId).stream().filter(Row::opened).toList();
    Map<String, Airlock> byId =
        airlocks.list(spaceId).stream().collect(Collectors.toMap(Airlock::id, Function.identity()));
    GlobalDocument global = globals.document();
    return opened.stream()
        .sorted(
            Comparator.comparing(Row::airlockId)
                .thenComparing(Row::version, AirlockVersionDocument.VERSION_ORDER))
        .map(row -> describeOpened(space, byId.get(row.airlockId()), row, global))
        .toList();
  }

  /**
   * What the opened version offers a version built from it: its prompt and model to start from, the
   * tools it lists to tick among, the models its airlock sees to pick among.
   */
  public OpenedVersionDTO describeOpened(Space space, Airlock airlock, Row row) {
    return describeOpened(space, airlock, row, globals.document());
  }

  private OpenedVersionDTO describeOpened(
      Space space, Airlock airlock, Row row, GlobalDocument global) {
    VersionFormDTO form = VersionFormDTO.from(row, json);
    return new OpenedVersionDTO(
        row.airlockId(),
        airlock.name(),
        row.version(),
        row.description(),
        form.llm(),
        form.prompt(),
        toolsListed(form, row.jar()),
        modelsSeen(global, space, airlock),
        properties.maxPromptChars());
  }

  /** The tools the version lists, in its order, as its code publishes them. */
  private static List<OpenedVersionDTO.Tool> toolsListed(
      VersionFormDTO form, JarInspector.Contents jar) {
    if (jar == null) {
      return List.of();
    }
    return form.tools().stream()
        .flatMap(name -> jar.tools().stream().filter(tool -> tool.name().equals(name)).limit(1))
        .map(tool -> new OpenedVersionDTO.Tool(tool.name(), tool.description(), tool.dataSource()))
        .toList();
  }

  /**
   * The models every version of the airlock sees, each id once and as the nearest level defines it,
   * which is the one a version naming that id answers with.
   */
  private static List<OpenedVersionDTO.Model> modelsSeen(
      GlobalDocument global, Space space, Airlock airlock) {
    Map<String, List<Llm>> levels = AirlockService.airlockLlmLevels(global, space, airlock);
    return levels.values().stream()
        .flatMap(List::stream)
        .map(Llm::id)
        .distinct()
        .map(id -> AirlockVersion.MainLlm.of(id, levels))
        .map(llm -> new OpenedVersionDTO.Model(llm.id(), llm.model()))
        .toList();
  }
}
