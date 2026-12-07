package com.acme.planning.support;

import com.reportix.aisolate.sdk.AIsolateManager;
import com.reportix.aisolate.sdk.AirlockRef;
import com.reportix.aisolate.sdk.Llm;
import com.reportix.aisolate.sdk.Principal;
import java.util.Set;
import javax.sql.DataSource;

/**
 * A hand-written {@link AIsolateManager} for handler tests: a fixed user, no platform behind. The
 * verifier reads only the exchange's evidence, so the fake has no LLM and no data source.
 */
public record FakeAIsolateManager(Principal principal, AirlockRef airlock)
    implements AIsolateManager {

  /** Nora, the CEO, on the workforce-cost airlock. */
  public FakeAIsolateManager() {
    this(
        new Principal("nora", "nora@example.com", Set.of("ceo")),
        new AirlockRef("test-space", "workforce-cost", "v1", "test"));
  }

  /** No model behind it: every id is one this airlock does not define. */
  @Override
  public Llm llm(String id) {
    throw new IllegalArgumentException(
        airlock.space() + "/" + airlock.airlock() + " has no LLM " + id);
  }

  /** No database behind it: every id is one this airlock does not define. */
  @Override
  public DataSource dataSource(String id) {
    throw new IllegalArgumentException(
        airlock.space() + "/" + airlock.airlock() + " has no data source " + id);
  }

  @Override
  public System.Logger log() {
    return System.getLogger(FakeAIsolateManager.class.getName());
  }
}
