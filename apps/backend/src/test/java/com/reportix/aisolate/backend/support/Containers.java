package com.reportix.aisolate.backend.support;

import org.testcontainers.containers.PostgreSQLContainer;

/** AIsolate's own database, migrated by the application under test; Keycloak is shared. */
public final class Containers {

  private static PostgreSQLContainer aisolate;

  /** AIsolate's own control plane; the backend runs its migrations against it. */
  public static synchronized PostgreSQLContainer aisolate() {
    if (aisolate == null) {
      aisolate =
          new PostgreSQLContainer("postgres:18")
              .withDatabaseName("aisolate")
              .withUsername("aisolate")
              .withPassword("aisolate");
      // Every Spring context under test holds its own pool of 10, and Spring keeps up to 32 of them
      // before it closes any: 320, and room beside them for the tests' own connections. At 300 the
      // suite's 31st context was refused ("too many clients").
      aisolate.withCommand("postgres", "-c", "max_connections=400");
      aisolate.start();
    }
    return aisolate;
  }

  private Containers() {}
}
