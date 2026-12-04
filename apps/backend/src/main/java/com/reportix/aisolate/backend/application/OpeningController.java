package com.reportix.aisolate.backend.application;

import com.fasterxml.jackson.annotation.JsonRawValue;
import com.reportix.aisolate.backend.domain.opening.OpeningDTO;
import com.reportix.aisolate.backend.domain.opening.OpeningNoteDTO;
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
 * The openings of a person's audit text (docs/api.md): the auditor requests one for any space, a
 * space's developer for that space; an approver who is not its requester approves or denies it; its
 * requester withdraws it before a decision or closes it once approved; the auditor, the approver
 * and the admin read every request and the record, a developer who is none of them their own
 * requests and the events of their own.
 *
 * <p>Every parameter and body is taken as text and read after the endpoint's role: a caller the
 * role refuses is told 403 whatever they sent, and a value that is wrong is told by its name.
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
   * @param view {@code mine}, {@code waiting} or {@code all}; {@code mine} alone for a requester
   *     who reads no opening but their own
   * @param state those in this state as of now alone
   */
  @GetMapping
  @PreAuthorize(Access.OWN_OPENINGS_READER)
  public OpeningsPage list(
      @RequestParam(defaultValue = "all") String view,
      @RequestParam(required = false) String state,
      @RequestParam(required = false) String cursor,
      @RequestParam(defaultValue = "50") String limit) {
    return openings.list(view, state, cursor, limit);
  }

  // /events and /verify are their own endpoints: a literal path wins over {id}.
  @GetMapping("/{id}")
  @PreAuthorize(Access.OWN_OPENINGS_READER)
  public OpeningDTO get(@PathVariable String id) {
    return openings.get(OpeningService.id(id));
  }

  /** {@code {"note": "…"}}, optional; 200 with the opening approved. */
  @PostMapping("/{id}/approve")
  @PreAuthorize(Access.APPROVER)
  public OpeningDTO approve(@PathVariable String id, @RequestBody(required = false) String body) {
    long opening = OpeningService.id(id);
    return openings.approve(opening, OpeningNoteDTO.parse(body).note());
  }

  /** {@code {"note": "…"}}, required; 200 with the opening denied. */
  @PostMapping("/{id}/deny")
  @PreAuthorize(Access.APPROVER)
  public OpeningDTO deny(@PathVariable String id, @RequestBody(required = false) String body) {
    long opening = OpeningService.id(id);
    return openings.deny(opening, OpeningNoteDTO.parse(body).note());
  }

  /**
   * Its requester's alone, while it awaits a decision: the role admits every requester, the service
   * the one who asked.
   */
  @PostMapping("/{id}/withdraw")
  @PreAuthorize(Access.OPENING_REQUESTER)
  public OpeningDTO withdraw(@PathVariable String id) {
    return openings.withdraw(OpeningService.id(id));
  }

  /** Its requester's alone, while it is approved. */
  @PostMapping("/{id}/close")
  @PreAuthorize(Access.OPENING_REQUESTER)
  public OpeningDTO close(@PathVariable String id) {
    return openings.close(OpeningService.id(id));
  }

  /**
   * @param opening one opening's events alone; required of a requester who reads no opening but
   *     their own, and one of theirs
   * @param before the events before this id alone: a page's {@code next_cursor}
   */
  @GetMapping("/events")
  @PreAuthorize(Access.OWN_OPENINGS_READER)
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
