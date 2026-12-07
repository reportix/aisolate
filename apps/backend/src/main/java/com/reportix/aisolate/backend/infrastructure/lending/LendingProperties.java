package com.reportix.aisolate.backend.infrastructure.lending;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The lending's limit ({@code aisolate.lending.*}, set by the chart as {@code
 * AISOLATE_LENDING_MAX_AIRLOCKS} from the {@code platform.lending.maxAirlocks} the controller reads
 * too), so that a deploy refuses what the controller would leave out. At least 1, or the backend
 * does not start: 0 would refuse every borrowed tool, and a negative limit would read as none.
 *
 * @param maxAirlocks the most airlocks one version borrows from
 */
@ConfigurationProperties("aisolate.lending")
public record LendingProperties(@DefaultValue("8") int maxAirlocks) {

  public LendingProperties {
    if (maxAirlocks < 1) {
      throw new IllegalArgumentException(
          "aisolate.lending.max-airlocks: at least 1, not " + maxAirlocks);
    }
  }
}
