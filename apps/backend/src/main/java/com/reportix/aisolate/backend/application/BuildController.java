package com.reportix.aisolate.backend.application;

import com.reportix.aisolate.backend.domain.builder.BuildService;
import com.reportix.aisolate.backend.domain.builder.BuildSpaceDTO;
import com.reportix.aisolate.backend.domain.builder.OpenedVersionDTO;
import com.reportix.aisolate.backend.domain.space.SpaceService;
import com.reportix.aisolate.backend.infrastructure.security.Access;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The building pages of the AIsolate UI: what the admin, a space's developers and its builders read
 * and do to build versions from those a developer opened. These endpoints are all a builder who is
 * no developer reaches, and the only ones that name the checks admitting one ({@link
 * Access#BUILDER}, {@link Access#RECORD_READER}).
 */
@RestController
@RequestMapping("/v1")
@RequiredArgsConstructor
public class BuildController {

  private final SpaceService spaceService;
  private final BuildService buildService;
  private final Access access;

  /**
   * The spaces the caller builds in, each with their role in it: every space for the admin, those
   * they develop, those that list them as a builder; none for anyone else. A space's developers,
   * roles, models and data sources stay with {@link SpaceController}, which a builder never
   * reaches.
   */
  @GetMapping("/build/spaces")
  @PreAuthorize(Access.SIGNED_IN)
  public List<BuildSpaceDTO> spaces() {
    return access.buildSpaces(spaceService.listSpaces());
  }

  /**
   * The versions a developer opened for building in the space, each with what a version built from
   * it may start as and choose among: its prompt and model, the tools it lists, the models its
   * airlock sees, by id and name alone.
   */
  @GetMapping("/spaces/{spaceId}/build/opened")
  @PreAuthorize(Access.BUILDER)
  public List<OpenedVersionDTO> opened(@PathVariable String spaceId) {
    return buildService.listOpened(spaceId);
  }
}
