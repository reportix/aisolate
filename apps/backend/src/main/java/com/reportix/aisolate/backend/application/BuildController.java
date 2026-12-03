package com.reportix.aisolate.backend.application;

import com.reportix.aisolate.backend.domain.builder.BuildFormDTO;
import com.reportix.aisolate.backend.domain.builder.BuildRecordService;
import com.reportix.aisolate.backend.domain.builder.BuildService;
import com.reportix.aisolate.backend.domain.builder.BuildSpaceDTO;
import com.reportix.aisolate.backend.domain.builder.BuiltVersionDTO;
import com.reportix.aisolate.backend.domain.builder.CountsDTO;
import com.reportix.aisolate.backend.domain.builder.OpenedVersionDTO;
import com.reportix.aisolate.backend.domain.builder.PublicationService;
import com.reportix.aisolate.backend.domain.builder.VersionEvent;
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
 * versions a caller reads, saves and moves between states, and which counts and rows of the record
 * they read, is {@link BuildService}'s, {@link PublicationService}'s and {@link
 * BuildRecordService}'s to decide, by who built each. Approving and refusing a request are the
 * space's developers' and the admin's ({@link Access#DEVELOPER}). Every write is applied to the
 * cluster before it answers, and the answer says whether it was, and why not when a draft was kept
 * out of a cluster that would not keep it to its testers ({@link ClusterHeader}).
 */
@RestController
@RequestMapping("/v1")
@RequiredArgsConstructor
public class BuildController {

  private final SpaceService spaceService;
  private final BuildService buildService;
  private final PublicationService publicationService;
  private final BuildRecordService buildRecordService;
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

  /** The body of a request for publication and of a refusal: {@code {"note": …}}. */
  public record NoteDTO(String note) {

    /** The note sent; null when no body or no note was. */
    static String of(NoteDTO body) {
      return body == null ? null : body.note();
    }
  }

  /** Its builder asks for its publication, with a note for the reviewer or none. */
  @PostMapping("/spaces/{spaceId}/build/versions/{airlockId}/{version}/ask")
  @PreAuthorize(Access.BUILDER)
  public ResponseEntity<BuiltVersionDTO> ask(
      @PathVariable String spaceId,
      @PathVariable String airlockId,
      @PathVariable String version,
      @RequestBody(required = false) NoteDTO body) {
    BuiltVersionDTO asked = publicationService.ask(spaceId, airlockId, version, NoteDTO.of(body));
    return ClusterHeader.syncedSayingWhy(clusterSync, HttpStatus.OK, spaceId, asked);
  }

  /**
   * A developer of the space or the admin publishes a version that awaits approval, as they read
   * it: {@code If-Match} names the {@code updated_at} they read, and is required. A builder who is
   * no developer never reaches it, so never approves what they built (R11).
   */
  // The header is not required here: a caller the check refuses is told 403 before any 400.
  @PostMapping("/spaces/{spaceId}/build/versions/{airlockId}/{version}/approve")
  @PreAuthorize(Access.DEVELOPER)
  public ResponseEntity<BuiltVersionDTO> approve(
      @PathVariable String spaceId,
      @PathVariable String airlockId,
      @PathVariable String version,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    BuiltVersionDTO approved = publicationService.approve(spaceId, airlockId, version, ifMatch);
    return ClusterHeader.syncedSayingWhy(clusterSync, HttpStatus.OK, spaceId, approved);
  }

  /** A developer of the space or the admin returns a request to its builder, saying why. */
  @PostMapping("/spaces/{spaceId}/build/versions/{airlockId}/{version}/refuse")
  @PreAuthorize(Access.DEVELOPER)
  public ResponseEntity<BuiltVersionDTO> refuse(
      @PathVariable String spaceId,
      @PathVariable String airlockId,
      @PathVariable String version,
      @RequestBody(required = false) NoteDTO body) {
    BuiltVersionDTO refused =
        publicationService.refuse(spaceId, airlockId, version, NoteDTO.of(body));
    return ClusterHeader.syncedSayingWhy(clusterSync, HttpStatus.OK, spaceId, refused);
  }

  /** Its builder stops a draft or a request; it leaves the cluster. */
  @PostMapping("/spaces/{spaceId}/build/versions/{airlockId}/{version}/stop")
  @PreAuthorize(Access.BUILDER)
  public ResponseEntity<BuiltVersionDTO> stop(
      @PathVariable String spaceId, @PathVariable String airlockId, @PathVariable String version) {
    BuiltVersionDTO stopped = publicationService.stop(spaceId, airlockId, version);
    return ClusterHeader.syncedSayingWhy(clusterSync, HttpStatus.OK, spaceId, stopped);
  }

  /** Its builder restarts a stopped version as a draft. */
  @PostMapping("/spaces/{spaceId}/build/versions/{airlockId}/{version}/restart")
  @PreAuthorize(Access.BUILDER)
  public ResponseEntity<BuiltVersionDTO> restart(
      @PathVariable String spaceId, @PathVariable String airlockId, @PathVariable String version) {
    BuiltVersionDTO restarted = publicationService.restart(spaceId, airlockId, version);
    return ClusterHeader.syncedSayingWhy(clusterSync, HttpStatus.OK, spaceId, restarted);
  }

  /** Its builder, a developer of the space or the admin withdraws it, for good. */
  @PostMapping("/spaces/{spaceId}/build/versions/{airlockId}/{version}/withdraw")
  @PreAuthorize(Access.BUILDER)
  public ResponseEntity<BuiltVersionDTO> withdraw(
      @PathVariable String spaceId, @PathVariable String airlockId, @PathVariable String version) {
    BuiltVersionDTO withdrawn = publicationService.withdraw(spaceId, airlockId, version);
    return ClusterHeader.syncedSayingWhy(clusterSync, HttpStatus.OK, spaceId, withdrawn);
  }

  /**
   * What a built version's exchanges came to, in numbers and never in text: for its builder, the
   * space's developers and the admin; another builder's is answered as one that does not exist. The
   * auditor reads the audit itself, not this.
   */
  @GetMapping("/spaces/{spaceId}/build/versions/{airlockId}/{version}/counts")
  @PreAuthorize(Access.BUILDER)
  public CountsDTO counts(
      @PathVariable String spaceId, @PathVariable String airlockId, @PathVariable String version) {
    return buildRecordService.counts(spaceId, airlockId, version);
  }

  /**
   * The record of the steps of the space's versions, newest first, 500 rows at most: every row for
   * the admin, the space's developers and the auditor; the rows of their own versions for a builder
   * who is none of those.
   *
   * @param airlock the rows of this airlock alone
   * @param version the rows of versions of this name alone
   * @param before the rows older than the one of this id alone: the next page
   */
  @GetMapping("/spaces/{spaceId}/build/events")
  @PreAuthorize(Access.RECORD_READER)
  public List<VersionEvent> events(
      @PathVariable String spaceId,
      @RequestParam(required = false) String airlock,
      @RequestParam(required = false) String version,
      @RequestParam(required = false) Long before) {
    return buildRecordService.events(spaceId, airlock, version, before);
  }
}
