package com.reportix.aisolate.airlock.infrastructure.connector;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.ProxySelector;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The connector pod's one client, for the identity provider and the tool server (Decision 8). */
class ConnectorHttpTest {

  @Test
  void
      givenTheConnectorsClient_whenBuilt_thenHttp11TheJvmsProxySelectorNoRedirectAndOneSecondToConnect() {
    // Arrange: the controller points the JVM's selector at the egress proxy, with the hosts that
    // bypass it, as for a gateway; a redirect would take the person's token or the secret elsewhere

    // Act
    HttpClient client = ConnectorHttp.client();

    // Assert
    assertThat(client.version()).isEqualTo(HttpClient.Version.HTTP_1_1);
    assertThat(client.proxy()).isEqualTo(Optional.ofNullable(ProxySelector.getDefault()));
    assertThat(client.followRedirects()).isEqualTo(HttpClient.Redirect.NEVER);
    assertThat(client.connectTimeout()).contains(Duration.ofSeconds(1));
  }
}
