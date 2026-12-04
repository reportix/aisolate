package com.reportix.aisolate.backend.domain.builder;

import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Built;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.airlock.VersionFormDTO;
import java.time.OffsetDateTime;
import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * A version built in the AIsolate UI as the building pages show it: what its builder decided, where
 * it stands, and the version it follows. It holds nothing of its airlock or its space beyond what
 * {@link OpenedVersionDTO} shows a builder.
 *
 * @param builtFrom the opened version it follows, whose current code it runs
 * @param builtBy its builder's e-mail, lower-cased
 * @param testers who may ask it while it is a draft, its builder first; null once published
 * @param invalidReason why it no longer fits the version it follows and runs nothing; null while it
 *     fits
 * @param publicationNote what its builder wrote when asking to publish it
 * @param reviewNote what the reviewer wrote when refusing that
 * @param endpoint the URL a chat client posts its messages to
 * @param revision counts its saves
 * @param opened the version it follows as it is now, with what a save may choose among; whether
 *     that version is still opened for new builds is not told here
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record BuiltVersionDTO(
    String airlockId,
    String version,
    String description,
    Built.State state,
    String builtFrom,
    String builtBy,
    List<String> testers,
    String llm,
    String prompt,
    List<String> tools,
    String invalidReason,
    String publicationNote,
    String reviewNote,
    String endpoint,
    int revision,
    OffsetDateTime createdAt,
    OffsetDateTime updatedAt,
    OpenedVersionDTO opened) {

  /**
   * @param row a built version's row
   * @param definition the row's definition, read as the form it was stored from
   */
  public static BuiltVersionDTO of(
      Row row, VersionFormDTO definition, String endpoint, OpenedVersionDTO opened) {
    Built built = row.built();
    return new BuiltVersionDTO(
        row.airlockId(),
        row.version(),
        row.description(),
        built.state(),
        built.from(),
        built.by(),
        built.testers(),
        definition.llm(),
        definition.prompt(),
        definition.tools(),
        built.invalidReason(),
        built.publicationNote(),
        built.reviewNote(),
        endpoint,
        row.revision(),
        row.createdAt(),
        row.updatedAt(),
        opened);
  }
}
