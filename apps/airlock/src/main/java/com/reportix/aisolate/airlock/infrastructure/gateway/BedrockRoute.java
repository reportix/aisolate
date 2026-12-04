package com.reportix.aisolate.airlock.infrastructure.gateway;

import com.reportix.aisolate.airlock.domain.chat.audit.GatewayLine.Outcome;
import com.reportix.aisolate.airlock.domain.gateway.AnswerRelay;
import com.reportix.aisolate.airlock.domain.gateway.Ending;
import com.reportix.aisolate.airlock.domain.gateway.GatewayCall;
import com.reportix.aisolate.airlock.domain.gateway.ModelRoute;
import com.reportix.aisolate.airlock.infrastructure.config.BedrockClient;
import com.reportix.aisolate.airlock.infrastructure.config.LlmCatalog;
import io.netty.handler.timeout.ReadTimeoutException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.extern.slf4j.Slf4j;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.async.SdkPublisher;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeAsyncClient;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseRequest;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseResponse;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseStreamOutput;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseStreamResponse;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseStreamResponseHandler;
import software.amazon.awssdk.services.bedrockruntime.model.MessageStopEvent;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The route to a model on Amazon Bedrock: the caller's request translated to Converse, or to
 * ConverseStream when streamed ({@link ConverseTranslation}), signed with the catalogue's keys for
 * the model's Region, and the answer translated back. Nothing of the caller's reaches AWS but what
 * the translation carries; no retry, as the clients are built ({@link BedrockClient}).
 *
 * <p>A failure is the caller's in OpenAI's error format: the catalogue's credentials refused or
 * without access, 502 {@code credentials_refused}, the service's words withheld since they may name
 * the account; a request Bedrock refuses as invalid, a schema the model refuses among them, 400
 * with the service's message, and a throttled one 429 with it, since it can quote only what the
 * caller sent; any other refusal 502 {@code upstream_error} naming the status, and an endpoint that
 * cannot be reached, or no connection of the pod's pool free in time, 502 {@code upstream_error}:
 * the model never heard of the call; no answer within the model read timeout, or the exchange's
 * maximum duration, 504 {@code timeout}. A model that refuses structured output is not asked again
 * without it: the caller asked for the schema. The log names the model, the status and the error
 * code, never what the service said.
 *
 * <p>A streamed answer opens to the caller once Bedrock answered 200 with its headers; a failure
 * before that is the caller's as above. ConverseStream's events reach the request's thread through
 * a queue, which it drains, each event within the model read timeout and the whole by the deadline;
 * each event's chunks are relayed as they come. A failure after it is the stream's last chunk: the
 * same error object, or {@code timeout}, or {@code upstream_error} for a stream broken off. The
 * caller gone, the answer cut or a limit passed, the call is cancelled, which closes its connection
 * and stops the model.
 */
@Slf4j
public final class BedrockRoute implements ModelRoute {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final String BROKEN_OFF = "the model's server broke off its answer";

  /**
   * What the SDK's Netty client's pool says when no connection frees within its acquire timeout.
   */
  private static final String ACQUIRE_TIMEOUT = "Acquire operation took longer";

  private final LlmCatalog.Entry entry;
  private final BedrockRuntimeClient sync;
  private final BedrockRuntimeAsyncClient async;
  private final ModelObservation spans;

  /**
   * @param sync the model's Converse client ({@link BedrockClient#runtime})
   * @param async the model's ConverseStream client ({@link BedrockClient#runtimeAsync})
   */
  public BedrockRoute(
      LlmCatalog.Entry entry,
      BedrockRuntimeClient sync,
      BedrockRuntimeAsyncClient async,
      ModelObservation spans) {
    this.entry = entry;
    this.sync = sync;
    this.async = async;
    this.spans = spans;
  }

  @Override
  public Ending call(GatewayCall call, AnswerRelay relay) {
    return spans.call(
        entry,
        call,
        () -> call.request().stream() ? streamed(call, relay) : plain(call, relay),
        relay.delivered());
  }

  /** One bound, as for a forwarded answer: a plain answer comes whole once the model is done. */
  private Ending plain(GatewayCall call, AnswerRelay relay) {
    Duration bound = bound(call);
    if (!bound.isPositive()) {
      return timedOut(relay);
    }
    ConverseRequest request =
        ConverseTranslation.request(call.request(), call.modelName()).toBuilder()
            .overrideConfiguration(config -> config.apiCallTimeout(bound))
            .build();
    ConverseResponse response;
    try {
      response = sync.converse(request);
    } catch (SdkException failed) {
      return failed(failed, false, relay);
    }
    ObjectNode completion =
        ConverseTranslation.completion(response, call.request().modelId(), id(call));
    relay.answer(completion, JSON.writeValueAsBytes(completion));
    return new Ending(Outcome.ANSWERED, 200);
  }

  /**
   * The headers within the bound, as for a plain answer; then each event within the model read
   * timeout, the whole by the deadline.
   */
  private Ending streamed(GatewayCall call, AnswerRelay relay) {
    if (!bound(call).isPositive()) {
      return timedOut(relay);
    }
    Events events = new Events();
    CompletableFuture<Void> pending =
        async.converseStream(
            ConverseTranslation.streamRequest(call.request(), call.modelName()), events);
    pending.whenComplete((done, failed) -> {
      if (failed != null) events.exceptionOccurred(failed);
    });
    ConverseTranslation.Chunks chunks =
        new ConverseTranslation.Chunks(call.request().modelId(), id(call));
    boolean open = false;
    boolean stopped = false;
    try {
      while (true) {
        Duration wait = bound(call);
        Object next = wait.isPositive() ? events.next(wait) : null;
        if (next == null) {
          // Silent for the model read timeout, or the deadline came
          return timedOut(relay);
        }
        if (next == Events.OPENED) {
          if (!relay.open()) {
            // The caller left before its stream opened: the relay says so
            return new Ending(Outcome.ANSWERED, 200);
          }
          open = true;
        } else if (next == Events.ENDED) {
          if (!stopped) {
            log.warn("gateway model {}: its stream ended before its message stopped", entry.id());
            return failed(relay, BROKEN_OFF);
          }
          relay.done();
          return new Ending(Outcome.ANSWERED, 200);
        } else if (next instanceof Events.Failed failure) {
          return failed(failure.cause(), open, relay);
        } else if (next instanceof ConverseStreamOutput event) {
          stopped = stopped || event instanceof MessageStopEvent;
          for (ObjectNode chunk : chunks.of(event)) {
            if (!relay.chunk(chunk, JSON.writeValueAsString(chunk))) {
              // Cut, or the caller left: the relay knows which
              return new Ending(Outcome.ANSWERED, 200);
            }
          }
        }
      }
    } catch (InterruptedException stopping) {
      Thread.currentThread().interrupt();
      return failed(relay, "the call to the model's server was stopped");
    } finally {
      // Whatever ended it, the call is given up: a stream not read to its end closes its
      // connection, so the model stops; a call already done is left as it is
      events.cancel();
      pending.cancel(true);
    }
  }

  /** The model read timeout, or the time left to the deadline when that is shorter. */
  private static Duration bound(GatewayCall call) {
    Duration left = Duration.between(Instant.now(), call.deadline());
    return left.compareTo(call.readTimeout()) < 0 ? left : call.readTimeout();
  }

  /** {@code chatcmpl-} and the trace id (Decision 14); a random one when nothing traces. */
  private static String id(GatewayCall call) {
    String trace =
        call.traceId() != null ? call.traceId() : UUID.randomUUID().toString().replace("-", "");
    return "chatcmpl-" + trace;
  }

  /**
   * A call that failed: Bedrock's refusal, no answer in time, or no answer at all.
   *
   * @param open whether the stream to the caller is open, so that the error is its last chunk
   */
  private Ending failed(Throwable failure, boolean open, AnswerRelay relay) {
    Throwable cause = unwrapped(failure);
    if (cause instanceof AwsServiceException refused) {
      return refused(refused, open, relay);
    }
    if (timeout(cause)) {
      return timedOut(relay);
    }
    log.warn(
        "gateway model {}: Bedrock {} ({})",
        entry.id(),
        open ? "broke off its stream" : "cannot be reached",
        cause.getClass().getSimpleName());
    if (open) {
      return failed(relay, BROKEN_OFF);
    }
    relay.reject(502, AnswerRelay.unreachable());
    return new Ending(Outcome.UPSTREAM_ERROR, 502);
  }

  /**
   * Bedrock's refusal, before the answer or in the stream. Its message is read for the caller from
   * the error's details, where the client's interceptor left it: the exception's own message holds
   * the status and the code alone, and so does the log.
   */
  private Ending refused(AwsServiceException refused, boolean open, AnswerRelay relay) {
    String code = BedrockClient.errorCode(refused);
    int status = refused.statusCode();
    log.warn(
        "gateway model {}: Bedrock answered HTTP {}{}",
        entry.id(),
        status,
        code.isEmpty() ? "" : " " + code);
    if (BedrockClient.CREDENTIALS_REFUSED.contains(code)
        || BedrockClient.ACCESS_DENIED.equals(code)
        || status == 401
        || status == 403) {
      relay.reject(502, AnswerRelay.credentialsRefused());
      return new Ending(Outcome.UPSTREAM_ERROR, 502);
    }
    AwsErrorDetails details = refused.awsErrorDetails();
    String message = details == null ? null : details.errorMessage();
    // In a stream, the service names its exceptions with a lower-case first letter
    if (message != null && "ValidationException".equalsIgnoreCase(code)) {
      relay.reject(400, AnswerRelay.error(message, "invalid_request_error", null, null));
      return new Ending(Outcome.UPSTREAM_ERROR, 400);
    }
    if (message != null && "ThrottlingException".equalsIgnoreCase(code)) {
      relay.reject(429, AnswerRelay.error(message, "requests", null, "rate_limit_exceeded"));
      return new Ending(Outcome.UPSTREAM_ERROR, 429);
    }
    return failed(relay, open ? BROKEN_OFF : "the model's server answered HTTP " + status);
  }

  private Ending timedOut(AnswerRelay relay) {
    log.warn("gateway model {}: no answer in time", entry.id());
    relay.reject(504, AnswerRelay.timedOut());
    return new Ending(Outcome.TIMEOUT, 504);
  }

  private static Ending failed(AnswerRelay relay, String message) {
    relay.reject(502, AnswerRelay.upstreamError(message));
    return new Ending(Outcome.UPSTREAM_ERROR, 502);
  }

  /** The failure itself, out of the future's wrappings. */
  private static Throwable unwrapped(Throwable failure) {
    Throwable cause = failure;
    while ((cause instanceof CompletionException || cause instanceof ExecutionException)
        && cause.getCause() != null) {
      cause = cause.getCause();
    }
    return cause;
  }

  /**
   * The call's own bound, or no answer within the model read timeout: the Apache client's socket
   * read, or the Netty client's, which it reports as an {@code IOException} caused by Netty's own.
   * A connection not made in time is the endpoint unreachable, as for a forwarded call: the Apache
   * client's {@code ConnectTimeoutException} holds the socket's {@code SocketTimeoutException} as
   * its cause, so it is told apart first. So is a connection the pod's own pool could not give in
   * time, which never reached the model: the Apache client's {@code ConnectionPoolTimeoutException}
   * is a {@code ConnectTimeoutException}, and the Netty client's is a {@code TimeoutException} that
   * the SDK itself tells apart by its message.
   */
  private static boolean timeout(Throwable failure) {
    if (failure instanceof ApiCallTimeoutException) {
      return true;
    }
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof org.apache.http.conn.ConnectTimeoutException
          || cause instanceof io.netty.channel.ConnectTimeoutException
          || acquireTimeout(cause)) {
        return false;
      }
      if (cause instanceof SocketTimeoutException
          || cause instanceof TimeoutException
          || cause instanceof ReadTimeoutException) {
        return true;
      }
    }
    return false;
  }

  /** As the SDK's {@code NettyUtils} knows its pool's acquire timeout: by its type and message. */
  private static boolean acquireTimeout(Throwable cause) {
    return cause instanceof TimeoutException
        && cause.getMessage() != null
        && cause.getMessage().contains(ACQUIRE_TIMEOUT);
  }

  /**
   * ConverseStream's answer as the request's thread reads it: its headers, each event, and its end
   * or its failure, in order. The events are asked for as they come, so that a caller slow to read
   * never makes Bedrock's connection wait; the answer is as large as the model writes it.
   */
  private static final class Events
      implements ConverseStreamResponseHandler, Subscriber<ConverseStreamOutput> {

    /** Bedrock answered 200 with its headers. */
    static final Object OPENED = new Object();

    /** The stream ended, its every event delivered. */
    static final Object ENDED = new Object();

    record Failed(Throwable cause) {}

    private final BlockingQueue<Object> queue = new LinkedBlockingQueue<>();
    private volatile Subscription subscription;
    private volatile boolean cancelled;

    /** The next of them within {@code wait}; null when none came. */
    Object next(Duration wait) throws InterruptedException {
      return queue.poll(wait.toNanos(), TimeUnit.NANOSECONDS);
    }

    /** Nothing more is read: the stream, when there is one, is cancelled. */
    void cancel() {
      cancelled = true;
      Subscription current = subscription;
      if (current != null) {
        current.cancel();
      }
    }

    @Override
    public void responseReceived(ConverseStreamResponse response) {
      queue.add(OPENED);
    }

    @Override
    public void onEventStream(SdkPublisher<ConverseStreamOutput> publisher) {
      publisher.subscribe(this);
    }

    @Override
    public void exceptionOccurred(Throwable failure) {
      queue.add(new Failed(failure));
    }

    /** The subscriber's end is the stream's: the client may say so before the last event. */
    @Override
    public void complete() {}

    @Override
    public void onSubscribe(Subscription subscription) {
      this.subscription = subscription;
      if (cancelled) {
        subscription.cancel();
      } else {
        subscription.request(Long.MAX_VALUE);
      }
    }

    @Override
    public void onNext(ConverseStreamOutput event) {
      queue.add(event);
    }

    @Override
    public void onError(Throwable failure) {
      queue.add(new Failed(failure));
    }

    @Override
    public void onComplete() {
      queue.add(ENDED);
    }
  }
}
