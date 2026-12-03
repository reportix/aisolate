package com.reportix.aisolate.backend.application;

import com.reportix.aisolate.backend.domain.builder.BuildFormDTO;
import com.reportix.aisolate.backend.domain.builder.BuildService;
import com.reportix.aisolate.backend.domain.builder.BuildSpaceDTO;
import com.reportix.aisolate.backend.domain.builder.BuiltVersionDTO;
import com.reportix.aisolate.backend.domain.builder.OpenedVersionDTO;
import com.reportix.aisolate.backend.domain.space.SpaceService;
import com.reportix.aisolate.backend.infrastructure.cluster.ClusterSyncService;
import com.reportix.aisolate.backend.infrastructure.security.Access;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The building pages of the AIsolate UI: what the admin, a space's developers and its builders read
 * and do to build versions from those a developer opened. These endpoints are all a builder who is
 * no developer reaches, and the only ones that name the checks admitting one ({@link
 * Access#BUILDER}, {@link Access#RECORD_READER}). The check admits to the space; which of its built
 * versions a caller reads and saves is {@link BuildService}'s to decide, by who built each. Every
 * write is applied to the cluster before it answers, and the answer says whether it was, and why
 * not when a draft was kept out of a cluster that would not keep it to its testers ({@link
 * ClusterHeader}).
 */
@RestController
@RequestMapping("/v1")
@RequiredArgsConstructor
public class BuildController {

  private final SpaceService spaceService;
  private final BuildService buildService;
  private final ClusterSyncService clusterSync;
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

  /**
   * The versions built in the space: every one for its developers and the admin, their own alone
   * for a builder who is neither.
   *
   * @param airlock those of this airlock alone
   * @param state those in this state alone, by the design's word: {@code draft}, {@code
   *     awaiting_approval}, {@code published}, {@code stopped} or {@code withdrawn}
   */
  // The state arrives as text: Spring would bind the enum by its constant's name, not by the word.
  @GetMapping("/spaces/{spaceId}/build/versions")
  @PreAuthorize(Access.BUILDER)
  public List<BuiltVersionDTO> versions(
      @PathVariable String spaceId,
      @RequestParam(required = false) String airlock,
      @RequestParam(required = false) String state) {
    return buildService.list(spaceId, airlock, state);
  }

  /** A draft built from an opened version; the caller is its builder and its first tester. */
  @PostMapping("/spaces/{spaceId}/build/versions")
  @PreAuthorize(Access.BUILDER)
  public ResponseEntity<BuiltVersionDTO> build(
      @PathVariable String spaceId, @RequestBody BuildFormDTO form) {
    BuiltVersionDTO built = buildService.build(spaceId, form);
    return ClusterHeader.syncedSayingWhy(clusterSync, HttpStatus.CREATED, spaceId, built);
  }

  /** One built version; another builder's is answered as one that does not exist. */
  @GetMapping("/spaces/{spaceId}/build/versions/{airlockId}/{version}")
  @PreAuthorize(Access.BUILDER)
  public BuiltVersionDTO version(
      @PathVariable String spaceId, @PathVariable String airlockId, @PathVariable String version) {
    return buildService.get(spaceId, airlockId, version);
  }

  /** A draft's save, by its builder alone; each save counts one revision. */
  @PutMapping("/spaces/{spaceId}/build/versions/{airlockId}/{version}")
  @PreAuthorize(Access.BUILDER)
  public ResponseEntity<BuiltVersionDTO> save(
      @PathVariable String spaceId,
      @PathVariable String airlockId,
      @PathVariable String version,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @RequestBody BuildFormDTO form) {
    BuiltVersionDTO saved = buildService.save(spaceId, airlockId, version, form, ifMatch);
    return ClusterHeader.syncedSayingWhy(clusterSync, HttpStatus.OK, spaceId, saved);
  }
}
