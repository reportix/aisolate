package com.reportix.aisolate.airlock.support;

import com.reportix.aisolate.identity.testing.Keycloak;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;

/**
 * An identity provider's token endpoint and discovery document for a connector's exchange: a JDK
 * server on 127.0.0.1 that either forwards each token request to the test Keycloak's users realm
 * and returns its answer, until a test sets one, or answers what a test sets. It counts the
 * requests and keeps, of each, what a test asserts on: the form's parameter names, its {@code
 * audience}, the header names and the values of every header but {@code Authorization}. The form's
 * other values and that header's are kept only to be compared, never shown: nothing that holds a
 * token or the secret is printed, so a failed assertion cannot quote one.
 */
public final class TokenEndpointStub implements AutoCloseable {

  /** Where the token endpoint is served, the path the default discovery document names. */
  public static final String TOKEN_PATH = "/token";

  public static final String DISCOVERY_PATH = "/.well-known/openid-configuration";

  /**
   * One request as the stub received it. Not a record: the form's values and the {@code
   * Authorization} header are compared through {@link #holds} and {@link #authorizedAs} alone, so
   * no accessor and no {@code toString()} hands them out.
   */
  public static final class Received {

    private final String method;
    private final String path;
    private final List<String> parameterNames;
    private final Map<String, String> headers;
    private final Map<String, String> form;
    private final String authorization;

    Received(
        String method,
        String path,
        List<String> parameterNames,
        Map<String, String> headers,
        Map<String, String> form,
        String authorization) {
      this.method = method;
      this.path = path;
      this.parameterNames = parameterNames;
      this.headers = headers;
      this.form = form;
      this.authorization = authorization;
    }

    public String method() {
      return method;
    }

    /** Its path, without the query. */
    public String path() {
      return path;
    }

    /** The names of its form's parameters, in order. */
    public List<String> parameterNames() {
      return parameterNames;
    }

    /** Its form's {@code audience}; null when it had none. */
    public String audience() {
      return form.get("audience");
    }

    /** The names of its headers, lower-case, in order. */
    public Set<String> headerNames() {
      return headers.keySet();
    }

    /**
     * The first value of that header, by its name in any case; null when it was not sent, and for
     * {@code Authorization}, whose value is compared through {@link #authorizedAs} alone.
     */
    public String header(String name) {
      String lower = name.toLowerCase(Locale.ROOT);
      return "authorization".equals(lower) ? null : headers.get(lower);
    }

    /** Whether the form's parameter {@code name} is exactly {@code value}; shows neither. */
    public boolean holds(String name, String value) {
      return value.equals(form.get(name));
    }

    /** Whether its {@code Authorization} header is exactly {@code value}; shows neither. */
    public boolean authorizedAs(String value) {
      return value.equals(authorization);
    }

    public boolean isTokenRequest() {
      return TOKEN_PATH.equals(path);
    }

    public boolean isDiscovery() {
      return DISCOVERY_PATH.equals(path);
    }

    @Override
    public String toString() {
      return "Received[method="
          + method
          + ", path="
          + path
          + ", parameterNames="
          + parameterNames
          + ", audience="
          + audience()
          + ", headerNames="
          + headers.keySet()
          + "]";
    }
  }

  /** What the token endpoint answers, as a test sets it. */
  private record Answer(int status, String contentType, String body, URI location) {}

  private final HttpServer server;
  private final ExecutorService executor;
  private final String forwardTo;
  private final List<Received> received = new CopyOnWriteArrayList<>();
  private volatile Answer answer;
  private volatile Answer discovery;
  private volatile Duration delay;

  /** Whether a token request is forwarded to Keycloak: one that forwards, until a test answers. */
  private volatile boolean forwarding;

  private TokenEndpointStub(HttpServer server, ExecutorService executor, String forwardTo) {
    this.server = server;
    this.executor = executor;
    this.forwardTo = forwardTo;
    defaults();
  }

  /** A stub that answers what a test sets; a 500 until it sets one. */
  public static TokenEndpointStub start() {
    return start(null);
  }

  /**
   * A stub that forwards each token request to the test Keycloak's users realm, its body and its
   * {@code Authorization} as received, and answers what Keycloak answered; once a test sets an
   * answer, that answer instead, until a {@link #reset()}.
   */
  public static TokenEndpointStub forwardingToKeycloak() {
    // Keycloak is read here alone: its class starts the container, which a stub that only answers
    // what a test sets has no need of
    return start(Keycloak.usersTokenEndpoint());
  }

  private static TokenEndpointStub start(String forwardTo) {
    try {
      ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
      TokenEndpointStub stub =
          new TokenEndpointStub(
              HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0), executor, forwardTo);
      stub.server.createContext("/", stub::handle);
      stub.server.setExecutor(executor);
      stub.server.start();
      return stub;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Its base address, which a test gives as the issuer whose discovery document it serves. */
  public URI issuer() {
    return URI.create(
        "http://" + server.getAddress().getHostString() + ":" + server.getAddress().getPort());
  }

  /** Its token endpoint. */
  public URI tokenUri() {
    return issuer().resolve(TOKEN_PATH);
  }

  /** Every token request answered with that status and that JSON body from now on. */
  public TokenEndpointStub answer(int status, String body) {
    return answer(status, "application/json", body);
  }

  /**
   * Every token request answered with that status and that body of that type from now on, by a stub
   * that forwards too, until its {@link #reset()}.
   */
  public TokenEndpointStub answer(int status, String contentType, String body) {
    answer = new Answer(status, contentType, body, null);
    forwarding = false;
    return this;
  }

  /** Every token request answered 302, its {@code Location} that address, from now on. */
  public TokenEndpointStub redirect(URI location) {
    answer = new Answer(302, null, "", location);
    forwarding = false;
    return this;
  }

  /**
   * What it received is forgotten and every setting is back to its default: forwarding to Keycloak
   * for a stub that forwards, a 500 for one that does not, its own discovery document, no delay.
   */
  public void reset() {
    received.clear();
    defaults();
  }

  private void defaults() {
    answer = new Answer(500, "text/plain", "no answer set", null);
    forwarding = forwardTo != null;
    discovery = null;
    delay = Duration.ZERO;
  }

  /**
   * The discovery document answered with that status and that JSON body from now on; until then it
   * is one naming the stub's own token endpoint.
   */
  public TokenEndpointStub discovery(int status, String body) {
    discovery = new Answer(status, "application/json", body, null);
    return this;
  }

  /** Every discovery answered 302, its {@code Location} that address, from now on. */
  public TokenEndpointStub discoveryRedirect(URI location) {
    discovery = new Answer(302, null, "", location);
    return this;
  }

  /** The discovery document naming the stub's own token endpoint again. */
  public TokenEndpointStub discoveryNamingItself() {
    discovery = null;
    return this;
  }

  /** How long every request waits before it is answered, from now on. */
  public TokenEndpointStub delay(Duration wait) {
    delay = wait;
    return this;
  }

  /** Every request received, in order. */
  public List<Received> received() {
    return List.copyOf(received);
  }

  /** How many requests were received, of every kind and at every path. */
  public int requests() {
    return received.size();
  }

  public List<Received> tokenRequests() {
    return received.stream().filter(Received::isTokenRequest).toList();
  }

  public List<Received> discoveries() {
    return received.stream().filter(Received::isDiscovery).toList();
  }

  /**
   * A client that sends each request for {@code origin} to the stub instead, as a name that
   * resolves to it would: an issuer of any scheme, {@code https} included, served here over plain
   * HTTP. Every other request, and every setting, is {@code client}'s.
   */
  public HttpClient clientStandingFor(URI origin, HttpClient client) {
    return new Rerouting(client, origin, issuer());
  }

  /** Releases every waiting answer, then stops. */
  @Override
  public void close() {
    server.stop(0);
    executor.shutdownNow();
  }

  private void handle(HttpExchange exchange) throws IOException {
    try (exchange) {
      byte[] body = exchange.getRequestBody().readAllBytes();
      String path = exchange.getRequestURI().getPath();
      received.add(receivedOf(exchange, path, new String(body, StandardCharsets.UTF_8)));
      if (!delay.isZero()) {
        try {
          Thread.sleep(delay);
        } catch (InterruptedException closed) {
          Thread.currentThread().interrupt();
          return;
        }
      }
      if (DISCOVERY_PATH.equals(path)) {
        Answer document = discovery;
        send(exchange, document != null ? document : namingItself());
      } else if (TOKEN_PATH.equals(path)) {
        send(exchange, forwarding ? forwarded(exchange, body) : answer);
      } else {
        exchange.sendResponseHeaders(404, -1);
      }
    }
  }

  private Answer namingItself() {
    return new Answer(
        200,
        "application/json",
        "{\"issuer\":\"" + issuer() + "\",\"token_endpoint\":\"" + tokenUri() + "\"}",
        null);
  }

  /** Keycloak's answer to the request as received; a proxy's 502 when it gave none. */
  private Answer forwarded(HttpExchange exchange, byte[] body) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create(forwardTo))
            .POST(HttpRequest.BodyPublishers.ofByteArray(body));
    for (String name : List.of("Authorization", "Content-Type", "Accept")) {
      String value = exchange.getRequestHeaders().getFirst(name);
      if (value != null) {
        request.header(name, value);
      }
    }
    try (HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
      HttpResponse<String> response =
          client.send(request.build(), HttpResponse.BodyHandlers.ofString());
      return new Answer(
          response.statusCode(),
          response.headers().firstValue("Content-Type").orElse("application/json"),
          response.body(),
          null);
    } catch (IOException | InterruptedException failed) {
      return new Answer(502, "text/plain", "", null);
    }
  }

  private static Received receivedOf(HttpExchange exchange, String path, String body) {
    Map<String, String> form = new LinkedHashMap<>();
    List<String> names = new ArrayList<>();
    if (!body.isEmpty()) {
      for (String pair : body.split("&")) {
        int equals = pair.indexOf('=');
        String name = decoded(equals < 0 ? pair : pair.substring(0, equals));
        names.add(name);
        form.put(name, equals < 0 ? "" : decoded(pair.substring(equals + 1)));
      }
    }
    // The Authorization header's value is kept apart, to be compared and never read back
    Map<String, String> headers = new TreeMap<>();
    exchange
        .getRequestHeaders()
        .forEach((name, values) -> {
          String lower = name.toLowerCase(Locale.ROOT);
          headers.put(lower, "authorization".equals(lower) ? "" : values.getFirst());
        });
    return new Received(
        exchange.getRequestMethod(),
        path,
        List.copyOf(names),
        Collections.unmodifiableMap(headers),
        form,
        exchange.getRequestHeaders().getFirst("Authorization"));
  }

  private static String decoded(String value) {
    return URLDecoder.decode(value, StandardCharsets.UTF_8);
  }

  private static void send(HttpExchange exchange, Answer answer) throws IOException {
    if (answer.location() != null) {
      exchange.getResponseHeaders().add("Location", answer.location().toString());
    }
    byte[] bytes = answer.body().getBytes(StandardCharsets.UTF_8);
    if (answer.contentType() != null) {
      exchange.getResponseHeaders().add("Content-Type", answer.contentType());
    }
    exchange.sendResponseHeaders(answer.status(), bytes.length == 0 ? -1 : bytes.length);
    if (bytes.length > 0) {
      exchange.getResponseBody().write(bytes);
    }
  }

  /**
   * The client of {@link #clientStandingFor}: a request whose origin is the one stood for goes to
   * the stub, its path and query kept, every header as built.
   */
  private static final class Rerouting extends HttpClient {

    private final HttpClient client;
    private final URI origin;
    private final URI stub;

    Rerouting(HttpClient client, URI origin, URI stub) {
      this.client = client;
      this.origin = origin;
      this.stub = stub;
    }

    private HttpRequest rerouted(HttpRequest request) {
      URI uri = request.uri();
      if (!uri.getScheme().equalsIgnoreCase(origin.getScheme())
          || !uri.getAuthority().equalsIgnoreCase(origin.getAuthority())) {
        return request;
      }
      URI there =
          URI.create(
              stub + uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery()));
      return HttpRequest.newBuilder(request, (name, value) -> true).uri(there).build();
    }

    @Override
    public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler)
        throws IOException, InterruptedException {
      return client.send(rerouted(request), handler);
    }

    @Override
    public <T> CompletableFuture<HttpResponse<T>> sendAsync(
        HttpRequest request, HttpResponse.BodyHandler<T> handler) {
      return client.sendAsync(rerouted(request), handler);
    }

    @Override
    public <T> CompletableFuture<HttpResponse<T>> sendAsync(
        HttpRequest request,
        HttpResponse.BodyHandler<T> handler,
        HttpResponse.PushPromiseHandler<T> pushes) {
      return client.sendAsync(rerouted(request), handler, pushes);
    }

    @Override
    public Optional<CookieHandler> cookieHandler() {
      return client.cookieHandler();
    }

    @Override
    public Optional<Duration> connectTimeout() {
      return client.connectTimeout();
    }

    @Override
    public Redirect followRedirects() {
      return client.followRedirects();
    }

    @Override
    public Optional<ProxySelector> proxy() {
      return client.proxy();
    }

    @Override
    public SSLContext sslContext() {
      return client.sslContext();
    }

    @Override
    public SSLParameters sslParameters() {
      return client.sslParameters();
    }

    @Override
    public Optional<Authenticator> authenticator() {
      return client.authenticator();
    }

    @Override
    public Version version() {
      return client.version();
    }

    @Override
    public Optional<Executor> executor() {
      return client.executor();
    }
  }
}
