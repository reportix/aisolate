package com.reportix.aisolate.backend.domain.opening;

import com.reportix.aisolate.backend.domain.airlock.InvalidFormException;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/**
 * A decision's body, as an approver sends it: {@code {"note": "…"}}. {@link OpeningService} checks
 * the note, which approve takes and deny requires.
 */
public record OpeningNoteDTO(String note) {

  /**
   * The body as sent, read here rather than bound by Spring, as a request's is: a caller the role
   * refuses is told 403 whatever they sent.
   *
   * @param json the body; null or blank when none was sent, which holds no note
   * @throws InvalidFormException 400: no JSON object ({@code body}), or a note that is neither text
   *     nor null
   */
  public static OpeningNoteDTO parse(String json) {
    if (json == null || json.isBlank()) {
      return new OpeningNoteDTO(null);
    }
    JsonNode body = OpeningRequestDTO.object(json);
    if (body == null) {
      throw new InvalidFormException(List.of("body: a JSON object of note"));
    }
    List<String> errors = new ArrayList<>();
    String note = OpeningRequestDTO.text(body, "note", errors);
    if (!errors.isEmpty()) {
      throw new InvalidFormException(errors);
    }
    return new OpeningNoteDTO(note);
  }
}
