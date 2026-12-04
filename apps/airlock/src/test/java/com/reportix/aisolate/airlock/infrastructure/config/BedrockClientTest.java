package com.reportix.aisolate.airlock.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.reportix.aisolate.airlock.support.ConverseStub;
import com.reportix.aisolate.airlock.support.ConverseStub.Answer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import io.micrometer.observation.ObservationRegistry;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeAsyncClient;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseStreamResponseHandler;
import software.amazon.awssdk.services.bedrockruntime.model.ValidationException;

/**
 * The AWS clients AIsolate builds: the egress proxy the controller gives the pod, a TLS endpoint
 * streamed from, and the jars.
 */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class BedrockClientTest {

  /** What the controller puts in the pod's {@code JDK_JAVA_OPTIONS}. */
  private static final List<String> PROXY_OPTIONS =
      List.of("https.proxyHost", "https.proxyPort", "http.nonProxyHosts");

  /** Where the JVM's trust is read from, which the TLS test points at its own certificate. */
  private static final List<String> TRUST_OPTIONS =
      List.of(
          "javax.net.ssl.trustStore",
          "javax.net.ssl.trustStorePassword",
          "javax.net.ssl.trustStoreType");

  private final Map<String, String> before = new HashMap<>();
  private final List<String> connects = new CopyOnWriteArrayList<>();
  private ServerSocket proxy;

  @BeforeEach
  void startTheProxy() throws IOException {
    PROXY_OPTIONS.forEach(name -> before.put(name, System.getProperty(name)));
    TRUST_OPTIONS.forEach(name -> before.put(name, System.getProperty(name)));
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
  void givenTheControllersProxyOptions_whenBedrockIsStreamed_thenTheConnectGoesThroughTheProxy() {
    // Arrange
    theControllersProxyOptions();

    // Act
    Throwable thrown =
        catchThrowable(() -> stream("https://bedrock-runtime.eu-central-1.amazonaws.com"));

    // Assert: the Netty client tunnels as the Apache one does, and the proxy closed the tunnel
    assertThat(connects).containsExactly("bedrock-runtime.eu-central-1.amazonaws.com:443");
    assertThat(thrown).isInstanceOf(CompletionException.class);
  }

  @Test
  void givenATlsEndpoint_whenStreamed_thenTheRequestReachesItOverHttp11(@TempDir Path dir)
      throws Exception {
    // Arrange: an endpoint whose certificate is made here, which the JVM is told to trust
    Path keystore = dir.resolve("endpoint.p12");
    Process keytool =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair",
                "-alias",
                "endpoint",
                "-keyalg",
                "RSA",
                "-keysize",
                "2048",
                "-dname",
                "CN=127.0.0.1",
                "-ext",
                "SAN=ip:127.0.0.1",
                "-validity",
                "1",
                "-storetype",
                "PKCS12",
                "-keystore",
                keystore.toString(),
                "-storepass",
                "changeit")
            .redirectErrorStream(true)
            .start();
    keytool.getInputStream().readAllBytes();
    assertThat(keytool.waitFor()).isZero();
    HttpsServer endpoint = tlsEndpoint(keystore);
    List<String> received = new CopyOnWriteArrayList<>();
    endpoint.createContext(
        "/",
        exchange -> {
          try (exchange) {
            received.add(exchange.getProtocol() + " " + exchange.getRequestURI().getRawPath());
            exchange.getRequestBody().readAllBytes();
            byte[] body = "{\"message\":\"reached\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("x-amzn-ErrorType", "ValidationException:");
            exchange.sendResponseHeaders(400, body.length);
            exchange.getResponseBody().write(body);
          }
        });
    endpoint.start();
    System.setProperty("javax.net.ssl.trustStore", keystore.toString());
    System.setProperty("javax.net.ssl.trustStorePassword", "changeit");
    System.setProperty("javax.net.ssl.trustStoreType", "PKCS12");

    try {
      // Act
      Throwable thrown =
          catchThrowable(() -> stream("https://127.0.0.1:" + endpoint.getAddress().getPort()));

      // Assert: the request reached it as HTTP/1.1, and its refusal came back, where a client
      // left to negotiate HTTP/1.1 by ALPN closes the connection before its request
      assertThat(received)
          .containsExactly("HTTP/1.1 /model/" + BedrockLlmTest.MODEL + "/converse-stream");
      assertThat(thrown).hasCauseInstanceOf(ValidationException.class);
    } finally {
      endpoint.stop(0);
    }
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
  void givenTheModuleWithoutSts_whenTheModelIsBuilt_thenItAnswersAndTheNettyClientIsThere() {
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

      // Assert: the build leaves STS out, which the module does not need; it ships the Netty
      // client, which a gateway's ConverseStream does
      assertThat(answer).isEqualTo("Hello.");
      assertThat(onTheClasspath("software.amazon.awssdk.services.sts.StsClient")).isFalse();
      assertThat(onTheClasspath("software.amazon.awssdk.http.nio.netty.NettyNioAsyncHttpClient"))
          .isTrue();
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

  /** An HTTPS server on 127.0.0.1 with the certificate in {@code keystore}. */
  private static HttpsServer tlsEndpoint(Path keystore) throws Exception {
    KeyStore store = KeyStore.getInstance("PKCS12");
    try (InputStream in = Files.newInputStream(keystore)) {
      store.load(in, "changeit".toCharArray());
    }
    KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    keys.init(store, "changeit".toCharArray());
    SSLContext tls = SSLContext.getInstance("TLS");
    tls.init(keys.getKeyManagers(), null, null);
    HttpsServer server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.setHttpsConfigurator(new HttpsConfigurator(tls));
    return server;
  }

  private static void stream(String endpoint) {
    LlmCatalog.Entry entry = BedrockLlmTest.entry(endpoint);
    try (BedrockRuntimeAsyncClient client =
        BedrockClient.runtimeAsync(
            URI.create(endpoint),
            Region.EU_CENTRAL_1,
            BedrockLlmTest.credentials(entry),
            Duration.ofSeconds(5),
            ProxySelector.getDefault())) {
      client
          .converseStream(
              request -> request.modelId(BedrockLlmTest.MODEL),
              ConverseStreamResponseHandler.builder().subscriber(event -> {}).build())
          .join();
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
