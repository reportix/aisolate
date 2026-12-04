package com.reportix.aisolate.airlock.support;

import com.reportix.aisolate.airlock.domain.chat.audit.AuditSeal;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The backend's ingest port as an airlock pod sees it, by the contract alone: {@code POST
 * /v1/audit/keys} answers a person's key, {@code POST /v1/audit/events} takes a line. It holds a
 * key pair of its own, so a test opens what the pod sealed with {@link #privateKey()}; or, once
 * told {@link #answerKeysPerPerson()}, one pair per person, as the backend keeps them, opened with
 * {@link #privateKeyOf(String)}.
 */
public final class AuditBackendStub implements AutoCloseable {

  /** One request to the key endpoint, as the stub received it. */
  public record KeyRequest(String authorization, String contentType, JsonNode body) {}

  public static final String KEY_ID = "pk_5d2c8a91e04f7b36";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** Made once per JVM: an RSA-3072 pair takes a while. */
  private static final KeyPair PAIR = pair();

  /** Each person's pair by their subject, made at their first request; kept for the JVM too. */
  private static final Map<String, KeyPair> PERSONS = new ConcurrentHashMap<>();

  private final List<KeyRequest> keyRequests = new CopyOnWriteArrayList<>();
  private final List<String> received = new CopyOnWriteArrayList<>();
  private volatile int keysStatus = 200;
  private volatile String keysBody = keyAnswer(KEY_ID, publicKey(), AuditSeal.ALGORITHM);
  private volatile int keysFailFrom = Integer.MAX_VALUE;
  private volatile int keysFailStatus = 503;
  private volatile int ingestStatus = 201;
  private volatile boolean keysPerPerson;
  private HttpServer server;
  private int port;
  private boolean paused;

  private AuditBackendStub() {}

  /** On a free port. */
  public static AuditBackendStub start() {
    AuditBackendStub stub = new AuditBackendStub();
    stub.listen(0);
    return stub;
  }

  /** The body of a 200 from the key endpoint. */
  public static String keyAnswer(String keyId, byte[] publicKey, String algorithm) {
    return JSON.writeValueAsString(
        Map.of(
            "key_id",
            keyId,
            "public_key",
            Base64.getEncoder().encodeToString(publicKey),
            "algorithm",
            algorithm));
  }

  /** The stub's public key, as DER SubjectPublicKeyInfo. */
  public static byte[] publicKey() {
    return PAIR.getPublic().getEncoded();
  }

  /** The stub's private key, as DER PKCS#8, which opens what the pod sealed. */
  public static byte[] privateKey() {
    return PAIR.getPrivate().getEncoded();
  }

  public URI keysUrl() {
    return URI.create("http://127.0.0.1:" + port() + "/v1/audit/keys");
  }

  public URI ingestUrl() {
    return URI.create("http://127.0.0.1:" + port() + "/v1/audit/events");
  }

  public int port() {
    return port;
  }

  /** From now on the key endpoint answers this. */
  public AuditBackendStub answerKeys(int status, String body) {
    keysStatus = status;
    keysBody = body;
    return this;
  }

  /**
   * From now on the key endpoint answers each subject with a pair of that person's own, its key id
   * naming them, so a line opens with its own person's key alone.
   */
  public AuditBackendStub answerKeysPerPerson() {
    keysPerPerson = true;
    return this;
  }

  /** The private key of the person a subject names, as DER PKCS#8, made if they have none yet. */
  public static byte[] privateKeyOf(String subject) {
    return PERSONS.computeIfAbsent(subject, person -> pair()).getPrivate().getEncoded();
  }

  /** From the n-th request to the key endpoint on, counted from 1, it answers 503. */
  public AuditBackendStub failKeysFrom(int request) {
    return failKeysFrom(request, 503);
  }

  /** From the n-th request to the key endpoint on, counted from 1, it answers this status. */
  public AuditBackendStub failKeysFrom(int request, int status) {
    keysFailFrom = request;
    keysFailStatus = status;
    return this;
  }

  /** From now on the ingest answers this; 201 takes the line. */
  public AuditBackendStub answerIngest(int status) {
    ingestStatus = status;
    return this;
  }

  public List<KeyRequest> keyRequests() {
    return keyRequests;
  }

  /** The lines the ingest took, in order. */
  public List<String> received() {
    return received;
  }

  /** Answers the key and takes every line again, and forgets what it saw. */
  public void reset() {
    keyRequests.clear();
    received.clear();
    keysStatus = 200;
    keysBody = keyAnswer(KEY_ID, publicKey(), AuditSeal.ALGORITHM);
    keysFailFrom = Integer.MAX_VALUE;
    keysFailStatus = 503;
    ingestStatus = 201;
    keysPerPerson = false;
  }

  /** Nothing listens on its port until {@link #resume()}: a closed port. */
  public void pause() {
    server.stop(0);
    paused = true;
  }

  /** Listens again on the same port, if {@link #pause()} stopped it. */
  public void resume() {
    if (!paused) return;
    listen(port);
    paused = false;
  }

  @Override
  public void close() {
    server.stop(0);
  }

  private void listen(int on) {
    try {
      server = HttpServer.create(new InetSocketAddress("127.0.0.1", on), 0);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    port = server.getAddress().getPort();
    server.createContext("/v1/audit/keys", this::keys);
    server.createContext("/v1/audit/events", this::events);
    server.start();
  }

  private void keys(HttpExchange exchange) throws IOException {
    byte[] body = exchange.getRequestBody().readAllBytes();
    JsonNode asked = JSON.readTree(body);
    keyRequests.add(
        new KeyRequest(
            exchange.getRequestHeaders().getFirst("Authorization"),
            exchange.getRequestHeaders().getFirst("Content-Type"),
            asked));
    boolean failing = keyRequests.size() >= keysFailFrom;
    if (keysPerPerson && !failing) {
      String subject = asked.path("subject").asString();
      KeyPair person = PERSONS.computeIfAbsent(subject, named -> pair());
      answer(
          exchange,
          200,
          keyAnswer(
              "pk_" + HexFormat.of().toHexDigits(subject.hashCode()) + "00000000",
              person.getPublic().getEncoded(),
              AuditSeal.ALGORITHM));
      return;
    }
    answer(exchange, failing ? keysFailStatus : keysStatus, failing ? "" : keysBody);
  }

  private void events(HttpExchange exchange) throws IOException {
    String line = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    int status = ingestStatus;
    if (status == 201) received.add(line);
    answer(exchange, status, "");
  }

  private static void answer(HttpExchange exchange, int status, String body) throws IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type", "application/json");
    exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
    if (bytes.length > 0) exchange.getResponseBody().write(bytes);
    exchange.close();
  }

  private static KeyPair pair() {
    try {
      KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
      rsa.initialize(3072);
      return rsa.generateKeyPair();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
