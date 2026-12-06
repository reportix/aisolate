package com.reportix.aisolate.airlock.infrastructure.conversation;

import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.OpenConversation;
import com.reportix.aisolate.sdk.Conversation;
import com.reportix.aisolate.sdk.PastQuestion;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.oauth2.jwt.Jwt;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A person's conversation kept at the backend: opened (C2) with the version's ingest token and the
 * person's token, then each answered exchange appended (C4) with the ingest token and the ticket
 * the open gave, never with the person's token: its question, and its answer document when that is
 * no longer than the open said the backend keeps (H2, H3). And the person's history (H5), asked
 * with both tokens, whose answer is relayed as H6 says.
 *
 * <p>Memory never fails an exchange: whatever the backend does, the open gives a conversation,
 * empty when it could not be opened, and nothing is appended to one that was not; neither call
 * throws. Each open and each append is counted ({@code aisolate.conversation.opens}, {@code
 * .appends}, labelled by the served version alone), and a failure is logged by its status or its
 * exception's class. History is counted by nothing (decision 14), and its failure logged alike.
 *
 * <p>Beside the MCP client and the client of the lending entries, the one class that reads the
 * person's raw token: it goes into the {@value #USER_TOKEN} header of the open and of a history
 * request and nowhere else, and is not kept once the request is sent. Nothing here logs, counts or
 * throws a token, the ticket, a question, an answer or the conversation's id.
 */
@Slf4j
public final class BackendConversations {

  /** The header the person's token travels in, on the open and on a history request alone. */
  static final String USER_TOKEN = "AIsolate-User-Token";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /**
   * A question's time as the backend writes it, the whole string: a date of the years 0001 to 9999,
   * an upper-case {@code T}, the time with its seconds (00 to 59), a fraction of one to nine digits
   * or none, and an upper-case {@code Z} or an offset {@code ±HH:MM} of 18 hours at most. With the
   * date existing and the instant between {@link #FIRST} and {@link #LAST}, this decides what is an
   * instant (conformance/README.md), not any parser's leniency: {@link Instant#parse} only reads
   * what the grammar admitted, and refuses a date that does not exist.
   */
  private static final Pattern INSTANT =
      Pattern.compile(
          "(?!0000)[0-9]{4}-[0-9]{2}-[0-9]{2}T([01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9]"
              + "(\\.[0-9]{1,9})?(Z|[+-]((0[0-9]|1[0-7]):[0-5][0-9]|18:00))");

  /** The first instant a pod holds: an offset can carry a time of the year 0001 out of it. */
  private static final Instant FIRST = Instant.parse("0001-01-01T00:00:00Z");

  /** The last instant a pod holds: an offset can carry a time of the year 9999 out of it. */
  private static final Instant LAST = Instant.parse("9999-12-31T23:59:59.999999999Z");

  /**
   * How long the pod waits for the backend, the person waiting with it: the open is one attempt,
   * the append is tried again after each pause, on a network failure, a wait run out or a 5xx; a
   * history request is one attempt (decision 15).
   *
   * @param connect to connect, within an attempt's wait
   * @param open the open's one attempt, whole: connected, sent and answered
   * @param append each attempt of the append, whole
   * @param pauses between the append's attempts: one fewer than its attempts
   * @param history a history request's one attempt, whole: its body read to the end
   */
  public record Waits(
      Duration connect, Duration open, Duration append, List<Duration> pauses, Duration history) {

    public static final Waits DEFAULT =
        new Waits(
            Duration.ofSeconds(2),
            Duration.ofSeconds(3),
            Duration.ofSeconds(3),
            List.of(Duration.ofMillis(200), Duration.ofSeconds(1)),
            Duration.ofSeconds(10));

    public Waits {
      pauses = List.copyOf(pauses);
    }
  }

  private final String endpoints;
  private final URI open;
  private final URI exchanges;
  private final Path tokenFile;
  private final MeterRegistry meters;
  private final Waits waits;
  private final HttpClient http;

  /**
   * @param base the backend's conversation endpoints, {@code …/v1/conversations}
   * @param tokenFile the version's ingest token, read for every call, the space, tab, CR and LF
   *     around it removed and nothing else
   */
  public BackendConversations(URI base, Path tokenFile, MeterRegistry meters, Waits waits) {
    this.endpoints = base.toString().replaceAll("/+$", "");
    this.open = URI.create(endpoints + "/open");
    this.exchanges = URI.create(endpoints + "/exchanges");
    this.tokenFile = tokenFile;
    this.meters = meters;
    this.waits = waits;
    this.http =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(waits.connect())
            // A redirect would carry the person's token to wherever it points; a proxy the process
            // is configured with, for the model's egress say, would carry it through that proxy.
            // The token goes to the configured URL and nowhere else.
            .followRedirects(HttpClient.Redirect.NEVER)
            .proxy(HttpClient.Builder.NO_PROXY)
            .build();
  }

  /**
   * C2, after admission. Any answer but a 200 whose body holds a ticket, a list of well-formed
   * questions and the largest answer kept gives an empty conversation under the requested id, to
   * which nothing is appended.
   *
   * @param jwt the admitted person's token, whose value the backend checks itself
   * @param requested the id the request named; null for none
   */
  public OpenConversation open(AirlockDefinition airlock, Jwt jwt, String requested) {
    String failure;
    String result = "unavailable";
    try {
      HttpResponse<String> answer =
          send(openRequest(airlock, jwt.getTokenValue(), requested), waits.open());
      Kept opened = answer.statusCode() == 200 ? read(airlock, answer.body(), requested) : null;
      if (opened != null) {
        count("opens", airlock, "opened");
        log.info(
            "conversation_opened airlock={}/{} questions={}",
            airlock.spaceId(),
            airlock.id(),
            opened.view().questions().size());
        return opened;
      }
      failure = String.valueOf(answer.statusCode());
      if (answer.statusCode() == 401) {
        result = "refused";
      }
    } catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
      failure = stopped.getClass().getSimpleName();
    } catch (IOException | RuntimeException failed) {
      // The class alone: a message could quote the request it was building.
      failure = failed.getClass().getSimpleName();
    }
    count("opens", airlock, result);
    log.warn("conversation not opened for {}/{}: {}", airlock.spaceId(), airlock.id(), failure);
    return new Kept(airlock, requested, Conversation.of(requested, List.of()), null, 0);
  }

  private HttpRequest openRequest(AirlockDefinition airlock, String userToken, String requested)
      throws IOException {
    ObjectNode body =
        JSON.createObjectNode()
            .put("space", airlock.spaceId())
            .put("airlock", airlock.id())
            .put("version", airlock.version());
    if (requested != null) {
      body.put("conversation", requested);
    }
    return HttpRequest.newBuilder(open)
        .timeout(waits.open())
        .header("Authorization", "Bearer " + ingestToken())
        .header(USER_TOKEN, userToken)
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
        .build();
  }

  /**
   * The conversation with its ticket, or null when the answer is not C2's: nothing in it is
   * trusted, and keys it does not know are ignored.
   */
  private Kept read(AirlockDefinition airlock, String body, String requested) {
    JsonNode answer;
    try {
      answer = JSON.readTree(body);
    } catch (JacksonException notJson) {
      return null;
    }
    if (answer == null) {
      return null;
    }
    JsonNode ticket = answer.get("ticket");
    JsonNode questions = answer.get("questions");
    JsonNode maxAnswerBytes = answer.get("max_answer_bytes");
    if (ticket == null
        || !ticket.isString()
        || trimmed(ticket.asString()).isEmpty()
        || questions == null
        || !questions.isArray()
        || !wholeNumber(maxAnswerBytes)) {
      return null;
    }
    List<PastQuestion> past = new ArrayList<>();
    for (JsonNode question : questions) {
      JsonNode text = question.get("text");
      JsonNode at = question.get("at");
      if (text == null
          || !text.isString()
          || at == null
          || !at.isString()
          || !INSTANT.matcher(at.asString()).matches()) {
        return null;
      }
      Instant when;
      try {
        when = Instant.parse(at.asString());
      } catch (DateTimeParseException notAnInstant) {
        return null;
      }
      if (when.isBefore(FIRST) || when.isAfter(LAST)) {
        return null;
      }
      past.add(new PastQuestion(text.asString(), when));
    }
    // The view's id is the one asked for: the answer's own is not read.
    return new Kept(
        airlock,
        requested,
        Conversation.of(requested, past),
        ticket.asString(),
        maxAnswerBytes.intValue());
  }

  /**
   * H2's limit: a JSON integer from 0 to 2147483647, and nothing a lenient reading takes for one: a
   * string of digits, a boolean, a number written with a fraction, {@code 64.0} included.
   */
  private static boolean wholeNumber(JsonNode limit) {
    return limit != null
        && limit.isIntegralNumber()
        && limit.canConvertToInt()
        && limit.intValue() >= 0;
  }

  /**
   * C4, after the audit line; never throws. The body holds every character beyond ASCII as itself,
   * as Jackson writes it by default: the backend reads at most 1 MiB and twice its limit of an
   * append, since a JSON string at most doubles a document so written, where an escape would make a
   * two-byte character six.
   */
  private void append(
      AirlockDefinition airlock,
      String ticket,
      int maxAnswerBytes,
      Instant at,
      String traceId,
      String question,
      String answer) {
    String failure;
    try {
      ObjectNode body = JSON.createObjectNode().put("ticket", ticket).put("at", at.toString());
      body.put("trace_id", traceId);
      body.put("question", question);
      body.put("answer", kept(answer, maxAnswerBytes));
      String sent = JSON.writeValueAsString(body);
      int attempt = 0;
      while (true) {
        boolean again;
        try {
          int status = send(appendRequest(sent), waits.append()).statusCode();
          if (status == 200 || status == 201) {
            count("appends", airlock, "stored");
            return;
          }
          failure = String.valueOf(status);
          again = status >= 500 && status <= 599;
        } catch (IOException unreachable) {
          failure = unreachable.getClass().getSimpleName();
          again = true;
        }
        if (!again || attempt == waits.pauses().size()) {
          break;
        }
        Thread.sleep(waits.pauses().get(attempt++));
      }
    } catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
      failure = stopped.getClass().getSimpleName();
    } catch (RuntimeException failed) {
      failure = failed.getClass().getSimpleName();
    }
    count("appends", airlock, "failed");
    log.warn(
        "conversation exchange not stored for {}/{}: {}", airlock.spaceId(), airlock.id(), failure);
  }

  /**
   * The answer when its UTF-8 is at most the open's limit, else null: the question is kept whatever
   * the answer's size, and the backend checks that size again.
   */
  private static String kept(String answer, int maxAnswerBytes) {
    // No character takes less than a byte: one this long is too long, and is not encoded
    if (answer == null || answer.length() > maxAnswerBytes) {
      return null;
    }
    return answer.getBytes(StandardCharsets.UTF_8).length <= maxAnswerBytes ? answer : null;
  }

  private HttpRequest appendRequest(String body) throws IOException {
    return HttpRequest.newBuilder(exchanges)
        .timeout(waits.append())
        .header("Authorization", "Bearer " + ingestToken())
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(body))
        .build();
  }

  /**
   * What the pod answers a history request (H6): 200 with the backend's body as it came, 204, or
   * 400, 401, 404, 503 with an empty body, the pod's own problem document then said instead. The
   * backend's refusals are never relayed: their {@code instance} holds the path asked, the
   * conversation's id in it.
   *
   * @param status the pod's status
   * @param body the backend's body for a 200, else empty
   */
  public record Relayed(int status, byte[] body) {

    private static final byte[] NONE = new byte[0];
  }

  /**
   * H5 then H6, once the pod has admitted the person and checked what it was asked (H4): one
   * attempt, bounded whole by {@link Waits#history}, its body read to the end before it is relayed.
   * The backend's URL is built of the configured endpoints, the space, the airlock and the id, each
   * already a name or a checked id, and of the version, the limit and the cursor, in that order:
   * nothing in it is encoded from free text. Never throws: what H6 does not relay answers 503,
   * logged by the backend's status or the exception's class.
   *
   * @param method {@code GET} or {@code DELETE}
   * @param jwt the admitted person's token, whose value the backend checks itself
   * @param id the conversation, {@code default} or an id; null for the list and the delete of all
   * @param limit the page's size as the person sent it, already checked; null when not given
   * @param cursor where the page starts as the person sent it, already checked; null when not given
   */
  public Relayed history(
      String method, AirlockDefinition airlock, Jwt jwt, String id, String limit, String cursor) {
    String failure;
    try {
      HttpResponse<byte[]> answer =
          send(
              historyRequest(method, airlock, jwt.getTokenValue(), id, limit, cursor),
              HttpResponse.BodyHandlers.ofByteArray(),
              waits.history());
      switch (answer.statusCode()) {
        case 200 -> {
          return new Relayed(200, answer.body());
        }
        case 204, 400, 401 -> {
          return new Relayed(answer.statusCode(), Relayed.NONE);
        }
        case 404, 409 -> {
          // Gone, or not kept here: either way the person has no such conversation
          return new Relayed(404, Relayed.NONE);
        }
        default -> failure = String.valueOf(answer.statusCode());
      }
    } catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
      failure = stopped.getClass().getSimpleName();
    } catch (IOException | RuntimeException failed) {
      // The class alone: a message could quote the request, the conversation's id in its path.
      failure = failed.getClass().getSimpleName();
    }
    log.warn(
        "conversation history not served for {}/{}: {}", airlock.spaceId(), airlock.id(), failure);
    return new Relayed(503, Relayed.NONE);
  }

  private HttpRequest historyRequest(
      String method,
      AirlockDefinition airlock,
      String userToken,
      String id,
      String limit,
      String cursor)
      throws IOException {
    StringBuilder url =
        new StringBuilder(endpoints)
            .append('/')
            .append(airlock.spaceId())
            .append('/')
            .append(airlock.id());
    if (id != null) {
      url.append('/').append(id);
    }
    url.append("?version=").append(airlock.version());
    if (limit != null) {
      url.append("&limit=").append(limit);
    }
    if (cursor != null) {
      url.append("&cursor=").append(cursor);
    }
    return HttpRequest.newBuilder(URI.create(url.toString()))
        .timeout(waits.history())
        .header("Authorization", "Bearer " + ingestToken())
        .header(USER_TOKEN, userToken)
        .method(method, HttpRequest.BodyPublishers.noBody())
        .build();
  }

  /** Read for every call, so that a new one is picked up. */
  private String ingestToken() throws IOException {
    return trimmed(Files.readString(tokenFile));
  }

  /**
   * The text without the space, tab, CR and LF at its start and at its end: what the token file may
   * have around the token, and all a blank ticket holds. Those four exactly, so that the other
   * runtime strips the same: {@link String#strip} and {@link String#isBlank} take more, and not
   * what Python's {@code str.strip()} takes. One pass from each end, never a pattern: the answer is
   * the backend's and untrusted, and a pattern for the end tries each start position of a run of
   * inner spaces against it, which takes the square of the run's length.
   */
  private static String trimmed(String text) {
    int start = 0;
    int end = text.length();
    while (start < end && around(text.charAt(start))) {
      start++;
    }
    while (end > start && around(text.charAt(end - 1))) {
      end--;
    }
    return text.substring(start, end);
  }

  private static boolean around(char c) {
    return c == ' ' || c == '\t' || c == '\r' || c == '\n';
  }

  /**
   * One attempt, bounded whole: the request's own timeout ends with the answer's headers, and a
   * body that never ends must not hold the person's exchange.
   */
  private HttpResponse<String> send(HttpRequest request, Duration wait)
      throws IOException, InterruptedException {
    return send(request, HttpResponse.BodyHandlers.ofString(), wait);
  }

  private <T> HttpResponse<T> send(
      HttpRequest request, HttpResponse.BodyHandler<T> body, Duration wait)
      throws IOException, InterruptedException {
    CompletableFuture<HttpResponse<T>> pending = http.sendAsync(request, body);
    try {
      return pending.get(wait.toNanos(), TimeUnit.NANOSECONDS);
    } catch (TimeoutException late) {
      pending.cancel(true);
      throw new HttpTimeoutException("no answer within " + wait);
    } catch (InterruptedException stopped) {
      pending.cancel(true);
      throw stopped;
    } catch (ExecutionException failed) {
      if (failed.getCause() instanceof IOException io) {
        throw io;
      }
      if (failed.getCause() instanceof RuntimeException runtime) {
        throw runtime;
      }
      throw new IOException(failed.getCause().getClass().getSimpleName());
    }
  }

  private void count(String what, AirlockDefinition airlock, String result) {
    meters
        .counter(
            "aisolate.conversation." + what,
            "airlock",
            airlock.id(),
            "version",
            airlock.version(),
            "result",
            result)
        .increment();
  }

  /** Not a record: its toString would print the id, the questions and the ticket. */
  private final class Kept implements OpenConversation {

    private final AirlockDefinition airlock;
    private final String requested;
    private final Conversation view;

    /** Null when the open failed: nothing to append with. */
    private final String ticket;

    /** The largest answer document the backend keeps, in bytes of UTF-8; H2's. */
    private final int maxAnswerBytes;

    private Kept(
        AirlockDefinition airlock,
        String requested,
        Conversation view,
        String ticket,
        int maxAnswerBytes) {
      this.airlock = airlock;
      this.requested = requested;
      this.view = view;
      this.ticket = ticket;
      this.maxAnswerBytes = maxAnswerBytes;
    }

    @Override
    public String requested() {
      return requested;
    }

    @Override
    public Conversation view() {
      return view;
    }

    @Override
    public void record(Instant at, String traceId, String question, String answer) {
      if (ticket != null) {
        append(airlock, ticket, maxAnswerBytes, at, traceId, question, answer);
      }
    }
  }
}
