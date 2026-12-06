package com.reportix.aisolate.backend.support;

import com.reportix.aisolate.backend.domain.conversation.ConversationRetention;
import com.reportix.aisolate.identity.testing.Keycloak;
import java.time.Duration;
import java.util.List;
import org.awaitility.Awaitility;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.scheduling.config.Task;

/** Points the backend at the shared containers; the model and tool server are stubbed per test. */
public final class BackendTestConfig
    implements ApplicationContextInitializer<ConfigurableApplicationContext> {

  /** The install's audit ingest key, as the chart would share it with the controller. */
  public static final String INGEST_KEY = "test-ingest-key";

  /** The key stored credentials are sealed with in the tests. */
  public static final String CREDENTIALS_KEY = "test-credentials-key-of-at-least-32-chars";

  /** The master key every person's keys are wrapped under in the tests: the bytes 00 to 1f. */
  public static final String AUDIT_KEY = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=";

  /** That master key's reference: the first 4 bytes of its SHA-256, in hex. */
  public static final String AUDIT_KEY_REF = "630dcd29";

  @Override
  public void initialize(ConfigurableApplicationContext context) {
    TestPropertyValues.of(
            "spring.security.oauth2.resourceserver.jwt.issuer-uri=" + Keycloak.operatorsIssuerUri(),
            "aisolate.users.issuer-uri=" + Keycloak.usersIssuerUri(),
            "spring.datasource.url=" + Containers.aisolate().getJdbcUrl(),
            "spring.datasource.username=aisolate",
            "spring.datasource.password=aisolate",
            // Every cached context runs its own ingest port: a fixed one would collide.
            "aisolate.audit.ingest-port=0",
            "aisolate.audit.ingest-key=" + INGEST_KEY,
            "aisolate.credentials.key=" + CREDENTIALS_KEY,
            "aisolate.audit.keys.master-key=" + AUDIT_KEY,
            // The resync's schedule, which the lending record's reconciliation shares, pushed out
            // of
            // reach: a cached context outlives five minutes, and a run then would append rows a
            // test
            // did not cause. A test that wants a run calls it.
            "aisolate.cluster.resync=PT24H",
            // Test-only seed: the demo space and airlock the tests drive.
            "spring.flyway.locations=classpath:db/migration,classpath:db/migration-test")
        .applyTo(context);
    context.addApplicationListener(event -> {
      if (event instanceof ApplicationReadyEvent) {
        afterTheConversationRetentionsFirstRun(context);
      }
    });
  }

  /**
   * The context goes to the tests once the conversation retention's run at its start has ended. It
   * removes every conversation of a place that keeps none, and on its own thread it would remove
   * what a test stores in its first moments. The next run is six hours away: a test that wants one
   * calls it.
   */
  private static void afterTheConversationRetentionsFirstRun(ApplicationContext context) {
    // a scheduled method's task is named after it: <class>.<method>
    String run = ConversationRetention.class.getName() + ".run";
    List<Task> runs =
        context.getBean(ScheduledTaskHolder.class).getScheduledTasks().stream()
            .map(ScheduledTask::getTask)
            .filter(task -> task.toString().equals(run))
            .toList();
    if (runs.size() != 1) {
      throw new IllegalStateException("not scheduled once: " + run + " (" + runs + ")");
    }
    Awaitility.await(run + " at the start")
        .atMost(Duration.ofMinutes(1))
        .until(() ->
            switch (runs.getFirst().getLastExecutionOutcome().status()) {
              case SUCCESS, ERROR -> true;
              case NONE, STARTED -> false;
            });
  }
}
