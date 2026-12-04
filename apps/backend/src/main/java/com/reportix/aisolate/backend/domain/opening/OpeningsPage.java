package com.reportix.aisolate.backend.domain.opening;

import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * A page of openings, newest first.
 *
 * @param nextCursor what the next page is asked with; null on the last
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record OpeningsPage(List<OpeningDTO> openings, String nextCursor) {}
