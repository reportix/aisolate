package com.reportix.aisolate.backend.application;

import com.fasterxml.jackson.annotation.JsonRawValue;
import com.reportix.aisolate.backend.domain.opening.OpeningDTO;
import com.reportix.aisolate.backend.domain.opening.OpeningRecord;
import com.reportix.aisolate.backend.domain.opening.OpeningRequestDTO;
import com.reportix.aisolate.backend.domain.opening.OpeningService;
import com.reportix.aisolate.backend.domain.opening.OpeningsPage;
import com.reportix.aisolate.backend.infrastructure.security.Access;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * The openings of a person's audit text (docs/api.md): the auditor requests one; the auditor, the
 * approver and the admin read the requests and their record. The decisions are the approver's and
 * the requester's own endpoints.
 */
@RestController
@RequestMapping("/v1/audit/openings")
@RequiredArgsConstructor
public class OpeningController {

  private final OpeningService openings;

  /** A row of the record: {@code event} is the stored body itself, which its hash covers. */
  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  public record EventDTO(
      long id, Instant at, String prevHash, String hash, @JsonRawValue String event) {

    static EventDTO of(OpeningRecord.Entry entry) {
      return new EventDTO(entry.id(), entry.at(), entry.prevHash(), entry.hash(), entry.body());
    }
  }

  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  public record EventsDTO(List<EventDTO> events, String nextCursor) {}

  /**
   * A request to read one person's lines. The body is read as text, so a caller the role refuses is
   * told 403 whatever they sent, and a body that is no request is told which field is wrong.
   */
  @PostMapping
  @PreAuthorize(Access.OPENING_REQUESTER)
  public ResponseEntity<OpeningDTO> request(@RequestBody(required = false) String body) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(openings.request(OpeningRequestDTO.parse(body)));
  }

  /**
   * @param view {@code mine}, {@code waiting} or {@code all}
   * @param state those in this state as of now alone
   */
  @GetMapping
  @PreAuthorize(Access.OPENINGS_READER)
  public OpeningsPage list(
      @RequestParam(defaultValue = "all") String view,
      @RequestParam(required = false) String state,
      @RequestParam(required = false) String cursor,
      @RequestParam(defaultValue = "50") int limit) {
    return openings.list(view, state, cursor, limit);
  }

  // A number alone, so /events and /verify never reach it.
  @GetMapping("/{id:\\d+}")
  @PreAuthorize(Access.OPENINGS_READER)
  public OpeningDTO get(@PathVariable long id) {
    return openings.get(id);
  }

  /**
   * @param opening one opening's events alone
   * @param before the events before this id alone: a page's {@code next_cursor}
   */
  @GetMapping("/events")
  @PreAuthorize(Access.OPENINGS_READER)
  public EventsDTO events(
      @RequestParam(required = false) String opening,
      @RequestParam(required = false) String before) {
    OpeningService.EventsPage page = openings.events(opening, before);
    return new EventsDTO(page.events().stream().map(EventDTO::of).toList(), page.nextCursor());
  }

  @GetMapping("/verify")
  @PreAuthorize(Access.OPENINGS_READER)
  public OpeningRecord.Verification verify() {
    return openings.verify();
  }
}
