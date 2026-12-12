package com.reportix.aisolate.backend.domain.deploy;

import com.reportix.aisolate.backend.domain.Creator;
import com.reportix.aisolate.backend.domain.airlock.Airlock;
import com.reportix.aisolate.backend.domain.airlock.AirlockFormDTO;
import com.reportix.aisolate.backend.domain.airlock.AirlockNotFoundException;
import com.reportix.aisolate.backend.domain.airlock.AirlockRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockService;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersion;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.airlock.ConflictException;
import com.reportix.aisolate.backend.domain.airlock.DataSourceFormDTO;
import com.reportix.aisolate.backend.domain.airlock.DataSourceSecrets;
import com.reportix.aisolate.backend.domain.airlock.Documents;
import com.reportix.aisolate.backend.domain.airlock.InvalidFormException;
import com.reportix.aisolate.backend.domain.airlock.ToolServerFormDTO;
import com.reportix.aisolate.backend.domain.airlock.VersionFormDTO;
import com.reportix.aisolate.backend.domain.global.GlobalRepository;
import com.reportix.aisolate.backend.domain.lending.LendingChecks;
import com.reportix.aisolate.backend.domain.space.Space;
import com.reportix.aisolate.backend.domain.space.SpaceRepository;
import com.reportix.aisolate.backend.infrastructure.cluster.ClusterProperties;
import com.reportix.aisolate.backend.infrastructure.cluster.ClusterSyncService;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.BedrockModels;
import com.reportix.aisolate.config.Configuration;
import com.reportix.aisolate.config.GlobalDocument;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * One deploy of a project into its space: the project is one AirlockVersion, saved with its jar in
 * place when the version exists, created when it does not. Its airlock is the space's, made in the
 * AIsolate UI or by a deploy: the file's Airlock, when it has one, creates it, or saves each field
 * it writes over the stored one on every deploy, as the UI's form would, with a Secret for each
 * data source whose credentials the file carries. The file and the jar must agree: what the file
 * lists, the code carries; the loader and the version's own checks refuse otherwise, each once. A
 * tool the version borrows is refused before the version is saved when it is not lent to the
 * airlock, or the models cannot take its name ({@link LendingChecks#borrowing}). The airlock's
 * lending is held to its versions once the version is saved, so one deploy may create a version and
 * lend it. Everything or nothing: one transaction, the airlock's save included. A gateway and a
 * connector take no code: a deploy onto one is refused before anything is saved. The result says
 * where each Bedrock model the version sees processes its requests, and when its conversation
 * memory handlers will remember nothing because its airlock keeps no conversations.
 */
@Service
@RequiredArgsConstructor
public class DeployService {

  /** The handler lists of the file, with their stage in the code and what warnings call it. */
  private record Stage(String pointer, String code, String word) {}

  private static final List<Stage> STAGES =
      List.of(
          new Stage(
              "/spec/preLLM/contextPreparator/handlers", "context_prep", "context preparator"),
          new Stage("/spec/preLLM/conversationMemory/handlers", "memory", "conversation memory"),
          new Stage("/spec/postLLM/answerVerifier/handlers", "verifier", "verifier"));

  private final SpaceRepository spaces;
  private final AirlockRepository airlocks;
  private final AirlockVersionRepository versions;
  private final AirlockService airlockService;
  private final LendingChecks lendingChecks;
  private final GlobalRepository globals;
  private final ClusterSyncService clusterSync;
  private final ClusterProperties cluster;
  private final TransactionOperations transactions;
  private final JsonMapper json;

  /**
   * @param jar the project's code: its jar, or the zip of a Python project
   * @param language {@code python} for a zip; null or {@code java} for a jar
   * @param documentsYaml the project's {@code aisolate.yaml} as one YAML stream
   * @param variablesJson the values of the {@code ${NAME}} the file reads, as a JSON object
   * @throws com.reportix.aisolate.backend.domain.space.SpaceNotFoundException no such space
   * @throws AirlockNotFoundException the airlock the file names is not in the space, and the file
   *     has no Airlock to create it from
   * @throws ConflictException the airlock id is another space's
   * @throws InvalidFormException the jar, the file, the airlock or the version is refused; nothing
   *     is written
   */
  public DeployResultDTO deploy(
      String spaceId,
      MultipartFile jar,
      String language,
      String documentsYaml,
      String variablesJson,
      Creator actor) {
    spaces.require(spaceId);
    boolean python = isPython(language);
    Path file = readUpload(jar);
    try {
      // A jar's code runs in its scan: outside the transaction, so a constructor that never
      // returns holds no database connection. A Python artifact's manifest is only read.
      JarInspector.Contents contents = python ? ManifestReader.read(file) : JarInspector.read(file);
      DocumentForms.Project project =
          DocumentForms.scan(documentsYaml, DocumentForms.readVariables(variablesJson));
      DeployResultDTO saved =
          transactions.execute(status -> save(spaceId, file, contents, project, actor));
      // Committed: the cluster follows what the database holds.
      return cluster.enabled() ? saved.withCluster(clusterSync.sync(spaceId)) : saved;
    } finally {
      try {
        Files.deleteIfExists(file);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
  }

  /**
   * The deploy's transaction. A stored airlock is read under its row's lock once it is known to be
   * this space's, and the fields the file does not write are kept from that read: a save of the
   * airlock that commits meanwhile is waited for and kept, never written back over, and a save that
   * comes after waits for the deploy. Its locks follow the backend's one order ({@code
   * PublicationService}): the names lock first, always, since a deploy may create its airlock or
   * its version and a create takes it; then the airlock's row, its version's, and the versions
   * built from it ({@link AirlockService#updateVersion}).
   */
  private DeployResultDTO save(
      String spaceId,
      Path file,
      JarInspector.Contents contents,
      DocumentForms.Project project,
      Creator actor) {
    // Before any row: taken by the create after the airlock's, it closed a ring with the reset,
    // which holds the airlocks, and a create, which holds the names lock and waits for one of them.
    spaces.lockNames();
    Space space = spaces.require(spaceId);
    Optional<Airlock> found = airlocks.find(project.airlock());
    if (found.isPresent() && !found.get().spaceId().equals(spaceId)) {
      throw ConflictException.airlockTaken(project.airlock(), spaceId, found.get().spaceId());
    }
    if (found.isEmpty() && project.airlockDocument() == null) {
      throw new AirlockNotFoundException(
          project.airlock(),
          "Airlock "
              + project.airlock()
              + " is not in space "
              + spaceId
              + ": add its Airlock document to aisolate.yaml, or create it in the AIsolate UI");
    }
    Airlock airlock = found.isPresent() ? airlocks.lock(spaceId, project.airlock()) : null;
    if (airlock != null) {
      // Before the airlock's save, so nothing of the deploy is stored. A gateway and a connector
      // are made in the AIsolate UI or through the API, and neither runs code.
      versions
          .find(airlock.id(), project.version())
          .ifPresent(stored -> {
            VersionFormDTO form = VersionFormDTO.from(stored, json);
            String kind =
                form.isConnector() ? "a connector" : form.isGateway() ? "a gateway" : null;
            if (kind != null) {
              throw prefixed(
                  "AirlockVersion " + project.name(),
                  new InvalidFormException(
                      List.of(
                          "version: " + stored.label() + " is " + kind + ", which takes no code")));
            }
          });
    }
    boolean airlockCreated = false;
    boolean airlockUpdated = false;
    if (project.airlockDocument() != null) {
      AirlockFormDTO form = DocumentForms.toAirlockForm(project, space, airlock);
      try {
        // The lending is checked once the version is saved: it may name the one this deploy
        // creates.
        if (airlock == null) {
          airlock = airlockService.createAirlock(spaceId, form, actor, false);
          airlockCreated = true;
        } else if (changes(airlock, form)) {
          airlock = airlockService.updateAirlock(spaceId, airlock.id(), form, null, false);
          airlockUpdated = true;
        }
      } catch (InvalidFormException refused) {
        throw prefixed("Airlock " + project.airlock(), refused);
      }
    }
    GlobalDocument global = globals.document();
    AirlockVersionDocument document =
        DocumentForms.parse(project, contents, global, space, airlock);
    // Section 4.3, before anything of the version is written: the same sentence whatever the
    // reason a borrowed tool is not lent, and past the limit the whole version.
    List<String> borrowing = lendingChecks.borrowing(airlock, document.spec().tools());
    if (!borrowing.isEmpty()) {
      throw prefixed(
          DocumentForms.FILE + ": AirlockVersion " + project.name(),
          new InvalidFormException(borrowing));
    }
    VersionFormDTO form = DocumentForms.toForm(document);
    AirlockVersionRepository.Code code = new AirlockVersionRepository.Code(file, contents);
    boolean created = versions.find(airlock.id(), project.version()).isEmpty();
    AirlockVersion saved;
    try {
      saved =
          created
              ? airlockService.createVersion(spaceId, airlock.id(), form, code, actor)
              : airlockService.updateVersion(
                  spaceId, airlock.id(), project.version(), form, code, null);
    } catch (InvalidFormException refused) {
      throw prefixed("AirlockVersion " + project.name(), refused);
    }
    // What the airlock's save left to the end of the deploy's transaction: a refusal rolls back the
    // version and the airlock with it. An airlock this deploy did not save lends as it did, and
    // its lending version's save was held to it above.
    if (airlockCreated || airlockUpdated) {
      List<String> lending = lendingChecks.lendingProblems(airlock);
      if (!lending.isEmpty()) {
        throw prefixed("Airlock " + project.airlock(), new InvalidFormException(lending));
      }
    }
    return new DeployResultDTO(
        new DeployResultDTO.AirlockOutcome(
            airlock.id(), airlock.name(), airlockCreated, airlockUpdated),
        new DeployResultDTO.VersionOutcome(
            saved.version(), saved.description(), saved.revision(), saved.endpoint(), created),
        new DeployResultDTO.Jar(
            contents.digest(),
            contents.toolNames(),
            contents.handlers().stream().map(JarInspector.Handler::name).toList()),
        warnings(project.document(), contents),
        notices(document, global, space, airlock),
        null);
  }

  /**
   * Whether saving the form would change the stored airlock: no save when nothing differs, so a
   * form the AIsolate UI has open is not refused as saved by someone else. Every field of the form
   * counts, the tool callers included, so the deploy reports the airlock updated when the file
   * changes who may call its tools. A password or a client secret is always a change: the Secret it
   * replaces is not read back to compare. A model the UI gave its keys keeps them while the
   * project's row of its id keeps the provider and the URL. The tool servers keep their Secrets as
   * the models do: a deploy's form holds the stored ones ({@link DocumentForms#toAirlockForm}), so
   * they never count as a change.
   */
  static boolean changes(Airlock stored, AirlockFormDTO form) {
    AirlockFormDTO wanted =
        form.withDataSources(DataSourceSecrets.keepRefs(stored.dataSources(), form.dataSources()))
            .withLlms(DataSourceSecrets.keepRefs(stored.llms(), form.llms()))
            .withToolServers(DataSourceSecrets.keepRefs(stored.toolServers(), form.toolServers()));
    return !wanted.equals(stored.form())
        || wanted.dataSources().stream().anyMatch(DataSourceFormDTO::bringsCredentials)
        || wanted.toolServers().stream().anyMatch(ToolServerFormDTO::bringsCredentials);
  }

  private static InvalidFormException prefixed(String document, InvalidFormException refused) {
    return new InvalidFormException(
        refused.getErrors().stream().map(error -> document + ": " + error).toList());
  }

  /**
   * What the code carries and the file lists nowhere: the model cannot call that tool, that handler
   * never runs. A name the file lists and the code lacks is refused by the loader (tools) and the
   * version's own check (handlers), unless it is a borrowed tool ({@code <airlock>/<tool>}), which
   * is the lending airlock's and never the code's.
   *
   * @param version the project's AirlockVersion as the scan read it
   */
  static List<String> warnings(JsonNode version, JarInspector.Contents code) {
    List<String> warnings = new ArrayList<>();
    List<String> tools = names(version, "/spec/tools");
    code.toolNames().stream()
        .filter(tool -> !tools.contains(tool))
        .forEach(tool ->
            warnings.add(
                "tool " + tool + " of this project is not in tools, so the model cannot call it"));
    for (Stage stage : STAGES) {
      List<String> listed = names(version, stage.pointer());
      code.handlerNames(stage.code()).stream()
          .filter(handler -> !listed.contains(handler))
          .forEach(handler ->
              warnings.add(
                  stage.word()
                      + " "
                      + handler
                      + " of this project is listed nowhere and runs nowhere"));
    }
    return warnings;
  }

  /**
   * Where each Bedrock model the version sees processes its requests, as far as its id tells
   * ({@link BedrockModels.Residency}): one line per model, by id, over the catalogue its pods
   * resolve. The AIsolate UI's model form says the same of one model. Then one line when the
   * version lists conversation memory handlers and its airlock keeps no conversations: they run and
   * recall nothing, which is no error, so nothing else would say it.
   */
  static List<String> notices(
      AirlockVersionDocument version, GlobalDocument global, Space space, Airlock airlock) {
    Configuration resolved =
        new Configuration(
            null,
            global,
            Map.of(space.id(), Documents.toSpace(space)),
            Map.of(airlock.id(), Documents.toAirlock(airlock)),
            Map.of(version.name(), version));
    List<String> notices = new ArrayList<>();
    resolved.llmsOf(version.name()).stream()
        .filter(llm -> AirlockVersionDocument.BEDROCK.equals(llm.provider()))
        .forEach(llm ->
            notices.add(
                "model "
                    + llm.id()
                    + ": "
                    + BedrockModels.Residency.of(llm.model())
                        .notice(llm.model(), BedrockModels.region(llm.url()))));
    if (!version.memoryHandlers().isEmpty() && !airlock.conversations().keep()) {
      notices.add(
          "conversationMemory: Airlock "
              + airlock.id()
              + " keeps no conversations (spec.conversations.keep), so "
              + String.join(", ", version.memoryHandlers())
              + " will remember nothing");
    }
    return notices;
  }

  /** The names a list of the file holds; blank ones are the loader's to refuse. */
  private static List<String> names(JsonNode version, String pointer) {
    return version
        .at(pointer)
        .valueStream()
        .map(name -> name.asString(""))
        .filter(name -> !name.isBlank())
        .toList();
  }

  /**
   * @throws InvalidFormException a language AIsolate runs no code in
   */
  private static boolean isPython(String language) {
    if (language == null
        || language.isBlank()
        || language.equals(AirlockVersionDocument.Jar.JAVA)) {
      return false;
    }
    if (language.equals(AirlockVersionDocument.Jar.PYTHON)) {
      return true;
    }
    throw new InvalidFormException(List.of("language: java or python, not " + language));
  }

  /**
   * The uploaded jar as a file of its own, which the caller deletes: never in memory whole.
   *
   * @throws InvalidFormException {@code jar: required} without one
   */
  private static Path readUpload(MultipartFile jar) {
    // A browser sends an empty file input as an empty part: no jar either.
    if (jar == null || jar.isEmpty()) {
      throw new InvalidFormException(List.of("jar: required"));
    }
    try {
      Path file = Files.createTempFile("version-", ".jar");
      // The container's part is on disk already: this moves it when it can, else copies.
      jar.transferTo(file.toFile());
      return file;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
