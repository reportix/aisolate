package com.reportix.aisolate.backend.domain.space;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.reportix.aisolate.backend.domain.airlock.AirlockFormDTO;
import com.reportix.aisolate.backend.domain.airlock.DataSourceFormDTO;
import com.reportix.aisolate.backend.domain.airlock.LlmFormDTO;
import com.reportix.aisolate.config.Names;
import com.reportix.aisolate.identity.Emails;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * What the admin fills in for a space: its identity, its developers (by the token's e-mail), who
 * edit its airlocks and deploy into it, its builders (by the token's e-mail too), who build
 * versions in it and reach nothing else of it, the roles (the token's roles claim, exact) that may
 * ask every airlock of it, as may an airlock's own roles, and the LLMs and data sources its
 * airlocks share beside the global ones, each optional. Validated here; stored as the columns and
 * the definition JSON of a space.
 *
 * @param builders unpadded, with the letters {@code A} to {@code Z} lower-cased ({@link
 *     Emails#lower}), as the token's e-mail is when the two are compared. Null when the request
 *     named none, unlike every other list here, which reads empty: a save tells a request that
 *     knows of no builders from one that removes them all ({@link #withBuildersIfAbsent})
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record SpaceFormDTO(
    String id,
    String name,
    String description,
    List<String> developers,
    List<String> builders,
    List<String> roles,
    List<LlmFormDTO> llms,
    List<DataSourceFormDTO> dataSources) {

  public SpaceFormDTO {
    // The label is optional: without one the id is the name every reader shows.
    name = name == null || name.isBlank() ? id : name;
    description = strip(description);
    developers = AirlockFormDTO.stripEach(developers);
    builders =
        builders == null
            ? null
            : AirlockFormDTO.stripEach(builders).stream().map(Emails::lower).toList();
    roles = AirlockFormDTO.asTyped(roles);
    llms = LlmFormDTO.clean(llms);
    dataSources = dataSources == null ? List.of() : List.copyOf(dataSources);
  }

  /** Without an id, a free one from the name ({@link AirlockFormDTO#deriveId}). */
  public SpaceFormDTO withIdFromName(Predicate<String> taken) {
    return AirlockFormDTO.hasIdOrNoName(id, name)
        ? this
        : new SpaceFormDTO(
            AirlockFormDTO.deriveId(name, "space", AirlockFormDTO.MAX_ID, taken),
            name,
            description,
            developers,
            builders,
            roles,
            llms,
            dataSources);
  }

  public SpaceFormDTO withDataSources(List<DataSourceFormDTO> rows) {
    return new SpaceFormDTO(id, name, description, developers, builders, roles, llms, rows);
  }

  public SpaceFormDTO withLlms(List<LlmFormDTO> rows) {
    return new SpaceFormDTO(id, name, description, developers, builders, roles, rows, dataSources);
  }

  /**
   * The form with {@code stored} for its builders when the request named none: no builder for a new
   * space, those the space has for an edit. A page or a script written before spaces had builders
   * sends no list, and must not take every builder off a space in silence; an empty list is the
   * admin's choice of none and stays.
   */
  public SpaceFormDTO withBuildersIfAbsent(List<String> stored) {
    return builders != null
        ? this
        : new SpaceFormDTO(id, name, description, developers, stored, roles, llms, dataSources);
  }

  /** One message per problem, each naming the field it is about. Empty means valid. */
  public List<String> validate() {
    List<String> errors = new ArrayList<>();
    if (id == null || !Names.SLUG.matcher(id).matches()) {
      errors.add("id: " + Names.SLUG_RULE);
    }
    Names.emailProblems(developers).forEach(problem -> errors.add("developers: " + problem));
    // One on both lists is the space's developer: the form need not refuse them.
    Names.emailProblems(builders == null ? List.of() : builders)
        .forEach(problem -> errors.add("builders: " + problem));
    AirlockFormDTO.checkRoles(roles, errors);
    errors.addAll(LlmFormDTO.validate(llms));
    errors.addAll(DataSourceFormDTO.validate(dataSources));
    return errors;
  }

  private static String strip(String s) {
    return s == null ? "" : s.strip();
  }
}
