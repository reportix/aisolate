package com.reportix.aisolate.airlock.infrastructure.http;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * The data of a stream's events, as server-sent events frame them: an event's {@code data:} lines
 * joined by a line break, the event ended by a blank line. Other fields ({@code event:}, {@code
 * id:}, {@code retry:}) and comments are skipped: neither the gateway nor a connector reads them. A
 * line ends with CRLF, LF or CR. One event's lines are read to {@code limit} bytes, and no further,
 * so a server that sends without end costs the pod no more than that; a reader that bounds a whole
 * stream counts it itself.
 */
public final class ServerSentEvents {

  private final InputStream in;
  private final long limit;
  private final byte[] buffer = new byte[8192];
  private int position;
  private int end;

  /** The last line ended with CR, so a LF that follows ends nothing. */
  private boolean afterCr;

  /**
   * @param limit the bytes one event's lines may hold, their ends not counted; every line since the
   *     last event counts, a comment's too
   */
  public ServerSentEvents(InputStream in, long limit) {
    this.in = in;
    this.limit = limit;
  }

  /**
   * The next event's data; null when the stream ends first, an event it was in the middle of
   * dropped, as server-sent events drop it.
   *
   * @param sign runs at each line the server sent, a sign of it
   * @throws TooLarge the event's lines are past the limit
   */
  public String next(Runnable sign) throws IOException {
    StringBuilder data = null;
    long read = 0;
    while (true) {
      byte[] line = line(limit - read);
      if (line == null) return null;
      sign.run();
      read += line.length;
      if (line.length == 0) {
        if (data != null) return data.toString();
        // An event of no data, a comment's that keeps the connection alive: no part of the next
        read = 0;
        continue;
      }
      String field = new String(line, StandardCharsets.UTF_8);
      if (!field.startsWith("data:")) continue;
      String value = field.startsWith("data: ") ? field.substring(6) : field.substring(5);
      if (data == null) {
        data = new StringBuilder(value);
      } else {
        data.append('\n').append(value);
      }
    }
  }

  /** The next line, without its end; null when the stream ends first. */
  private byte[] line(long max) throws IOException {
    ByteArrayOutputStream line = new ByteArrayOutputStream();
    while (true) {
      if (position == end) {
        if (!fill()) return null;
        continue;
      }
      if (afterCr) {
        afterCr = false;
        if (buffer[position] == '\n') {
          position++;
          continue;
        }
      }
      int start = position;
      while (position < end && buffer[position] != '\n' && buffer[position] != '\r') {
        position++;
      }
      if (line.size() + (long) (position - start) > max) {
        throw new TooLarge();
      }
      line.write(buffer, start, position - start);
      if (position < end) {
        afterCr = buffer[position++] == '\r';
        return line.toByteArray();
      }
    }
  }

  private boolean fill() throws IOException {
    int read = in.read(buffer);
    position = 0;
    end = Math.max(read, 0);
    return read >= 0;
  }
}
