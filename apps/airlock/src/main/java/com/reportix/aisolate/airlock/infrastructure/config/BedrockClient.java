package com.reportix.aisolate.airlock.infrastructure.config;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.time.Duration;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.http.apache.ApacheHttpClient;
import software.amazon.awssdk.http.apache.ProxyConfiguration;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeAsyncClient;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;

/**
 * The AWS client of one Bedrock model, built by AIsolate rather than by Spring AI's module: the
 * module's builder takes no endpoint (the catalogue's URL is the model's), keeps the SDK's retries
 * and a call timeout of its own, and builds a Netty client for streaming.
 */
final class BedrockClient {

  /**
   * What the module requires beside the client it calls, for streaming, which the airlock never
   * does. A stand-in rather than a real client, so that the build leaves out the SDK's Netty
   * client.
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
   * reads it to recognise a refused schema.
   */
  private static final ExecutionInterceptor WITHOUT_THE_SERVICES_WORDS =
      new ExecutionInterceptor() {
        @Override
        public Throwable modifyException(
            Context.FailedExecution failed, ExecutionAttributes attributes) {
          if (!(failed.exception() instanceof AwsServiceException refused)) {
            return failed.exception();
          }
          AwsErrorDetails details = refused.awsErrorDetails();
          String code =
              details == null || details.errorCode() == null ? "" : " " + details.errorCode();
          return refused.toBuilder().message("HTTP " + refused.statusCode() + code).build();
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
  static BedrockRuntimeClient runtime(
      URI endpoint,
      Region region,
      AwsCredentialsProvider credentials,
      Duration readTimeout,
      ProxySelector proxies) {
    ProxyConfiguration.Builder proxy =
        ProxyConfiguration.builder()
            .useSystemPropertyValues(false)
            .useEnvironmentVariableValues(false);
    Proxy selected = proxies.select(endpoint).getFirst();
    if (selected.type() == Proxy.Type.HTTP
        && selected.address() instanceof InetSocketAddress address) {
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
}
