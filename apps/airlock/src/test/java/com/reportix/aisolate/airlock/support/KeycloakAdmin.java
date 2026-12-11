package com.reportix.aisolate.airlock.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Keycloak;
import com.reportix.aisolate.identity.testing.Tokens;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import tools.jackson.databind.json.JsonMapper;

/** The admin API of the test Keycloak's realm acme, for the tests that change it as an admin. */
public final class KeycloakAdmin {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The admin API of the realm acme. */
  public static String realm() {
    return keycloak() + "/admin/realms/acme";
  }

  /**
   * A request to the admin API as Keycloak's bootstrap admin, which must succeed; its body. A
   * client's representation holds its secret, so a failure shows the status alone.
   */
  public static String send(HttpRequest.Builder request) {
    String admin = Tokens.forUser(keycloak() + "/realms/master", "admin-cli", "admin", "admin");
    HttpResponse<String> response = Http.send(Http.bearer(request, admin).build());
    assertThat(response.statusCode()).as("the admin API's status").isBetween(200, 299);
    return response.body();
  }

  /** Ends every session of that person in the realm acme, as an admin ends them. */
  public static void endSessions(String username) {
    send(
        HttpRequest.newBuilder(URI.create(realm() + "/users/" + userId(username) + "/logout"))
            .POST(HttpRequest.BodyPublishers.noBody()));
  }

  private static String userId(String username) {
    return JSON.readTree(
            send(
                HttpRequest.newBuilder(
                    URI.create(realm() + "/users?username=" + username + "&exact=true"))))
        .get(0)
        .path("id")
        .asString();
  }

  private static String keycloak() {
    return "http://" + Keycloak.KEYCLOAK.getHost() + ":" + Keycloak.KEYCLOAK.getMappedPort(8080);
  }

  private KeycloakAdmin() {}
}
