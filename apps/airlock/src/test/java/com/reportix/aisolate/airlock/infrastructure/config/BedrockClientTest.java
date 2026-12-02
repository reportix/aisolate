package com.reportix.aisolate.airlock.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.reportix.aisolate.airlock.support.ConverseStub;
import com.reportix.aisolate.airlock.support.ConverseStub.Answer;
import io.micrometer.observation.ObservationRegistry;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;

/** The AWS client AIsolate builds: the egress proxy the controller gives the pod, and its jars. */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class BedrockClientTest {

  /** What the controller puts in the pod's {@code JDK_JAVA_OPTIONS}. */
  private static final List<String> PROXY_OPTIONS =
      List.of("https.proxyHost", "https.proxyPort", "http.nonProxyHosts");

  private final Map<String, String> before = new HashMap<>();
  private final List<String> connects = new CopyOnWriteArrayList<>();
  private ServerSocket proxy;

  @BeforeEach
  void startTheProxy() throws IOException {
    PROXY_OPTIONS.forEach(name -> before.put(name, System.getProperty(name)));
    proxy = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
    Thread.ofVirtual().start(this::recordConnects);
  }

  @AfterEach
  void stopTheProxy() throws IOException {
    proxy.close();
    before.forEach((name, value) -> {
      if (value == null) {
        System.clearProperty(name);
      } else {
        System.setProperty(name, value);
      }
    });
  }

  @Test
  void givenTheControllersProxyOptions_whenBedrockIsCalled_thenTheConnectGoesThroughTheProxy() {
    // Arrange
    theControllersProxyOptions();

    // Act
    Throwable thrown =
        catchThrowable(() -> ask("https://bedrock-runtime.eu-central-1.amazonaws.com"));

    // Assert: the proxy closed the tunnel it was asked for, so the call fails
    assertThat(connects).containsExactly("bedrock-runtime.eu-central-1.amazonaws.com:443");
    assertThat(thrown).isInstanceOf(SdkClientException.class);
  }

  @Test
  void givenAHostInNonProxyHosts_whenCalled_thenNoConnectReachesTheProxy() {
    // Arrange: the in-cluster form of a model's host
    theControllersProxyOptions();

    // Act
    Throwable thrown = catchThrowable(() -> ask("https://models.svc"));

    // Assert: it went direct, and nothing here answers
    assertThat(connects).isEmpty();
    assertThat(thrown).isInstanceOf(SdkClientException.class);
  }

  @Test
  void givenTheModuleWithoutNettyOrSts_whenTheModelIsBuilt_thenItAnswers() {
    // Arrange
    try (ConverseStub stub = ConverseStub.start().answer(Answer.text("Hello."))) {
      LlmCatalog.Entry entry = BedrockLlmTest.entry(stub.url());

      // Act
      String answer =
          new BedrockLlm(
                  entry,
                  BedrockLlmTest.credentials(entry),
                  ObservationRegistry.NOOP,
                  Duration.ofSeconds(10))
              .chat("Say hello.");

      // Assert: the build leaves both out, and the module needs neither
      assertThat(answer).isEqualTo("Hello.");
      assertThat(onTheClasspath("software.amazon.awssdk.http.nio.netty.NettyNioAsyncHttpClient"))
          .isFalse();
      assertThat(onTheClasspath("software.amazon.awssdk.services.sts.StsClient")).isFalse();
    }
  }

  private void theControllersProxyOptions() {
    System.setProperty("https.proxyHost", "127.0.0.1");
    System.setProperty("https.proxyPort", String.valueOf(proxy.getLocalPort()));
    System.setProperty("http.nonProxyHosts", "localhost|*.svc");
  }

  private static void ask(String endpoint) {
    LlmCatalog.Entry entry = BedrockLlmTest.entry(endpoint);
    try (BedrockRuntimeClient client =
        BedrockClient.runtime(
            URI.create(endpoint),
            Region.EU_CENTRAL_1,
            BedrockLlmTest.credentials(entry),
            Duration.ofSeconds(5),
            ProxySelector.getDefault())) {
      client.converse(request -> request.modelId(BedrockLlmTest.MODEL));
    }
  }

  /**
   * A proxy that records each CONNECT's target (any other first line whole), then closes the tunnel
   * before it opens.
   */
  private void recordConnects() {
    while (!proxy.isClosed()) {
      try (Socket client = proxy.accept()) {
        String line =
            new BufferedReader(
                    new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII))
                .readLine();
        if (line != null) {
          connects.add(line.startsWith("CONNECT ") ? line.split(" ")[1] : line);
        }
      } catch (IOException closed) {
        return;
      }
    }
  }

  private static boolean onTheClasspath(String className) {
    try {
      Class.forName(className, false, BedrockClientTest.class.getClassLoader());
      return true;
    } catch (ClassNotFoundException absent) {
      return false;
    }
  }
}
