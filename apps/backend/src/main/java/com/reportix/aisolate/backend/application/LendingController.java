package com.reportix.aisolate.backend.application;

import com.reportix.aisolate.backend.domain.lending.LendingDTO;
import com.reportix.aisolate.backend.domain.lending.LendingEvent;
import com.reportix.aisolate.backend.domain.lending.LendingService;
import com.reportix.aisolate.backend.infrastructure.security.Access;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * An airlock's lending as the lending team reads it, under {@code
 * /spaces/{space}/airlocks/{airlock}/lending} (section 7.4 of the lending design): for the admin,
 * the auditor and a developer of the space ({@link Access#LENDING_READER}), whom the AIsolate UI
 * shows the airlock's Lending section. Both read; the lending is written with the airlock.
 */
@RestController
@RequestMapping("/v1")
@RequiredArgsConstructor
public class LendingController {

  private final LendingService lendingService;

  /**
   * The block, who borrows which tools through which versions and models, the calls lent by day in
   * numbers alone, and what moving the lending version would take from whom.
   */
  @GetMapping("/spaces/{spaceId}/airlocks/{id}/lending")
  @PreAuthorize(Access.LENDING_READER)
  public LendingDTO lending(@PathVariable String spaceId, @PathVariable String id) {
    return lendingService.lending(spaceId, id);
  }

  /**
   * The record of the lending, newest first, 500 rows at most. The admin and the auditor read the
   * record of an airlock that is gone, which it outlives; a developer reads it while the space
   * exists.
   *
   * @param before the rows older than the one of this id alone: the next page
   */
  @GetMapping("/spaces/{spaceId}/airlocks/{id}/lending/events")
  @PreAuthorize(Access.LENDING_READER)
  public List<LendingEvent> events(
      @PathVariable String spaceId,
      @PathVariable String id,
      @RequestParam(required = false) Long before) {
    return lendingService.events(spaceId, id, before);
  }
}
