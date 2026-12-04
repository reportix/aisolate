package com.reportix.aisolate.airlock.infrastructure.config;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.time.Duration;
import java.util.Set;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.http.Protocol;
import software.amazon.awssdk.http.ProtocolNegotiation;
import software.amazon.awssdk.http.apache.ApacheHttpClient;
import software.amazon.awssdk.http.apache.ProxyConfiguration;
import software.amazon.awssdk.http.nio.netty.NettyNioAsyncHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeAsyncClient;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The AWS clients of one Bedrock model, built by AIsolate rather than by Spring AI's module: the
 * module's builder takes no endpoint (the catalogue's URL is the model's), keeps the SDK's retries
 * and a call timeout of its own. Beside them, what the airlock's provider and a gateway's route
 * read of Bedrock the same way: the error codes of refused credentials, and the schema Bedrock is
 * sent.
 */
public final class BedrockClient {

  /**
   * The key or the signature not recognised. A Region the account has not enabled says the same.
   */
  public static final Set<String> CREDENTIALS_REFUSED =
      Set.of(
          "UnrecognizedClientException",
          "InvalidSignatureException",
          "SignatureDoesNotMatch",
          "IncompleteSignatureException",
          "MissingAuthenticationTokenException",
          "InvalidClientTokenId",
          "ExpiredTokenException");

  /** The credentials recognised, and not allowed to invoke the model. */
  public static final String ACCESS_DENIED = "AccessDeniedException";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /**
   * What the module requires beside the client it calls, for streaming, which the airlock never
   * does. A stand-in rather than a real client, so that each catalogue model does not start a Netty
   * client of its own for nothing: a gateway's route builds its own ({@link #runtimeAsync}).
   */
  static final BedrockRuntimeAsyncClient NO_ASYNC =
      (BedrockRuntimeAsyncClient)
          java.lang.reflect.Proxy.newProxyInstance(
              BedrockRuntimeAsyncClient.class.getClassLoader(),
              new Class<?>[] {BedrockRuntimeAsyncClient.class},
              (stub, method, args) ->
                  switch (method.getName()) {
                    case "toString" -> "BedrockClient.NO_ASYNC";
                    case "hashCode" -> System.identityHashCode(stub);
                    case "equals" -> stub == args[0];
                    default ->
                        throw new UnsupportedOperationException("the airlock does not stream");
                  });

  /**
   * Bedrock's refusal without the service's message, which can quote the conversation: the SDK puts
   * it in the exception's own message, and the module's model span records the exception the client
   * throws. It stays in {@link AwsErrorDetails#errorMessage()} alone, where {@link BedrockChat}
   * reads it to recognise a refused schema and a gateway's route to relay it to its caller.
   */
  private static final ExecutionInterceptor WITHOUT_THE_SERVICES_WORDS =
      new ExecutionInterceptor() {
        @Override
        public Throwable modifyException(
            Context.FailedExecution failed, ExecutionAttributes attributes) {
          if (!(failed.exception() instanceof AwsServiceException refused)) {
            return failed.exception();
          }
          String code = errorCode(refused);
          return refused.toBuilder()
              .message("HTTP " + refused.statusCode() + (code.isEmpty() ? "" : " " + code))
              .build();
        }
      };

  private BedrockClient() {}

  /**
   * The Converse client at {@code endpoint}, signing for {@code region}.
   *
   * @param readTimeout the pod's model read timeout
   * @param proxies the JDK's selector, which applies the proxy options the controller gives the pod
   *     ({@code https.proxyHost}, {@code https.proxyPort}, {@code http.nonProxyHosts}): the Apache
   *     client's own reading of the system properties takes {@code http.proxyHost} for an HTTPS
   *     endpoint
   */
  // Apache 4, which the SDK deprecates for Apache 5: the client the module's own builder uses, and
  // the one it puts on the compile classpath
  @SuppressWarnings("deprecation")
  public static BedrockRuntimeClient runtime(
      URI endpoint,
      Region region,
      AwsCredentialsProvider credentials,
      Duration readTimeout,
      ProxySelector proxies) {
    ProxyConfiguration.Builder proxy =
        ProxyConfiguration.builder()
            .useSystemPropertyValues(false)
            .useEnvironmentVariableValues(false);
    InetSocketAddress address = proxy(endpoint, proxies);
    if (address != null) {
      proxy.endpoint(URI.create("http://" + address.getHostString() + ":" + address.getPort()));
    }
    return BedrockRuntimeClient.builder()
        .httpClientBuilder(
            ApacheHttpClient.builder()
                .connectionTimeout(Duration.ofSeconds(5))
                .socketTimeout(readTimeout)
                .proxyConfiguration(proxy.build()))
        .endpointOverride(endpoint)
        .region(region)
        .credentialsProvider(credentials)
        // No retry and no call timeout of its own: the exchange's budget is the loop's, and a
        // retried call outlasts it
        .overrideConfiguration(config ->
            config
                .retryStrategy(AwsRetryStrategy.doNotRetry())
                .addExecutionInterceptor(WITHOUT_THE_SERVICES_WORDS))
        .build();
  }

  /**
   * The ConverseStream client at {@code endpoint}, signing for {@code region}: the SDK's Netty
   * client, as {@link #runtime} builds the Apache one, with the same timeouts, proxy, interceptor
   * and no retry.
   *
   * @param readTimeout the pod's model read timeout: how long the stream may stay silent
   * @param proxies as {@link #runtime} reads them
   */
  public static BedrockRuntimeAsyncClient runtimeAsync(
      URI endpoint,
      Region region,
      AwsCredentialsProvider credentials,
      Duration readTimeout,
      ProxySelector proxies) {
    software.amazon.awssdk.http.nio.netty.ProxyConfiguration.Builder proxy =
        software.amazon.awssdk.http.nio.netty.ProxyConfiguration.builder()
            .useSystemPropertyValues(false)
            .useEnvironmentVariableValues(false);
    InetSocketAddress address = proxy(endpoint, proxies);
    if (address != null) {
      proxy.scheme("http").host(address.getHostString()).port(address.getPort());
    }
    return BedrockRuntimeAsyncClient.builder()
        .httpClientBuilder(
            NettyNioAsyncHttpClient.builder()
                .connectionTimeout(Duration.ofSeconds(5))
                .readTimeout(readTimeout)
                // The service's default is HTTP/2 by ALPN, for its bidirectional stream, which a
                // gateway never opens: ConverseStream answers over HTTP/1.1 too, on any endpoint,
                // and a stream given up closes its connection, which stops the model. The client
                // negotiates no HTTP/1.1 by ALPN: left to the service's default, every TLS
                // connection closes before its request (measured against Bedrock, 2026-12-04)
                .protocol(Protocol.HTTP1_1)
                .protocolNegotiation(ProtocolNegotiation.ASSUME_PROTOCOL)
                .proxyConfiguration(proxy.build()))
        .endpointOverride(endpoint)
        .region(region)
        .credentialsProvider(credentials)
        .overrideConfiguration(config ->
            config
                .retryStrategy(AwsRetryStrategy.doNotRetry())
                .addExecutionInterceptor(WITHOUT_THE_SERVICES_WORDS))
        .build();
  }

  /**
   * The AWS error code, empty without one. The SDK reads it as the other runtime does: {@code
   * x-amzn-ErrorType} up to its first {@code :}, otherwise the body's {@code __type} after its last
   * {@code #}.
   */
  public static String errorCode(AwsServiceException refused) {
    AwsErrorDetails details = refused.awsErrorDetails();
    return details == null || details.errorCode() == null ? "" : details.errorCode();
  }

  /**
   * The schema with {@code additionalProperties: false} at the end of every object: Claude on
   * Bedrock accepts a schema only so, and the answer format's sets it nowhere. Compact, so that
   * both runtimes send the same bytes.
   */
  public static String closedSchema(String schema) {
    JsonNode root = JSON.readTree(schema);
    close(root);
    return JSON.writeValueAsString(root);
  }

  private static void close(JsonNode node) {
    node.values().forEach(BedrockClient::close);
    if (node instanceof ObjectNode object
        && object.path("type").isString()
        && "object".equals(object.path("type").stringValue())) {
      object.remove("additionalProperties");
      object.put("additionalProperties", false);
    }
  }

  /** The HTTP proxy the selector chooses for {@code endpoint}; null to go direct. */
  private static InetSocketAddress proxy(URI endpoint, ProxySelector proxies) {
    Proxy selected = proxies.select(endpoint).getFirst();
    return selected.type() == Proxy.Type.HTTP
            && selected.address() instanceof InetSocketAddress address
        ? address
        : null;
  }
}
