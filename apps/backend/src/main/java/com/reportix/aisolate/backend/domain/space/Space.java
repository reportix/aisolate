package com.reportix.aisolate.backend.domain.space;

import com.reportix.aisolate.backend.domain.airlock.DataSourceFormDTO;
import com.reportix.aisolate.backend.domain.airlock.LlmFormDTO;
import com.reportix.aisolate.identity.Emails;
import java.time.OffsetDateTime;
import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * One team's or product's space as the AIsolate UI shows it: its form's fields, its developers and
 * its builders (each by e-mail), the roles that may ask every airlock of it, and the LLMs and data
 * sources its airlocks share beside the global ones.
 *
 * @param builders who builds versions in it from those a developer opened, and reaches nothing else
 *     of it; never null
 * @param callerRole what the caller may do here: {@code admin} (everything) or {@code developer}
 *     (its airlocks); null where no caller is known, and for a builder, who is shown no space as
 *     this record holds it
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record Space(
    String id,
    String name,
    String description,
    List<String> developers,
    List<String> builders,
    List<String> roles,
    List<LlmFormDTO> llms,
    List<DataSourceFormDTO> dataSources,
    String createdBy,
    String createdByName,
    OffsetDateTime createdAt,
    OffsetDateTime updatedAt,
    String callerRole) {

  public static final String ADMIN = "admin";
  public static final String DEVELOPER = "developer";

  /** The role of one the space lists as a builder and not as a developer. */
  public static final String BUILDER = "builder";

  /** Whether the e-mail is one of its developers', compared without case. */
  public boolean develops(String email) {
    return email != null && developers.stream().anyMatch(email::equalsIgnoreCase);
  }

  /**
   * Whether the e-mail is one of its builders': the two compared exactly once {@link Emails#lower}
   * has folded the letters {@code A} to {@code Z} of both, as a draft's testers are compared, so
   * one person is one e-mail wherever a built version names them.
   */
  public boolean builds(String email) {
    // An empty e-mail is nobody's, whatever the list holds: the check holds on its own inputs, not
    // only behind a form that refuses a blank builder.
    if (email == null || email.isEmpty()) {
      return false;
    }
    String asking = Emails.lower(email);
    return builders.stream().anyMatch(builder -> Emails.lower(builder).equals(asking));
  }

  public Space withCallerRole(String role) {
    return new Space(
        id,
        name,
        description,
        developers,
        builders,
        roles,
        llms,
        dataSources,
        createdBy,
        createdByName,
        createdAt,
        updatedAt,
        role);
  }
}
