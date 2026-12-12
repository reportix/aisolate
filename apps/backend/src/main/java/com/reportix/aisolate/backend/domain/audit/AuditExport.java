package com.reportix.aisolate.backend.domain.audit;

import com.reportix.aisolate.auditreport.AuditReport;
import com.reportix.aisolate.backend.domain.opening.Opened;
import com.reportix.aisolate.backend.infrastructure.audit.AuditProperties;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The audit export's PDF and XBRL (docs/api.md): the lines {@link AuditService#all} found, as a
 * plain report to read and as the AIsolate Audit XBRL report. Both report an airlock's exchanges
 * and refusals, which the taxonomy and the layout are made for: a gateway's lines are left out of
 * them, with an opening or without, and the JSON export holds them as stored. A sealed line's
 * question, answer and tool arguments are in either only when the export's opening opened it; every
 * other sealed line says it is sealed, as without an opening.
 */
@Service
public class AuditExport {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final DateTimeFormatter UTC =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC);

  private final AuditReport.Entity entity;

  public AuditExport(AuditProperties properties) {
    try {
      entity = AuditReport.Entity.parse(properties.entity());
    } catch (IllegalArgumentException e) {
      throw new IllegalStateException(
          "AISOLATE_AUDIT_ENTITY must be an LEI or <scheme>:<id>, not " + properties.entity());
    }
  }

  /**
   * What the PDF's first lines say.
   *
   * @param from the export's {@code from}, null for no lower bound; {@code to} likewise
   * @param opening the opening the export names; null for none, and the PDF has no such field
   */
  public record Heading(
      String space,
      String search,
      String from,
      String to,
      Instant generated,
      String by,
      Long opening) {}

  /**
   * The xBRL-XML instance, UTF-8. Its period is the search's, in whole UTC days: from the oldest
   * line's day without {@code from}, to today without {@code to}. A line the report cannot use is
   * left out.
   *
   * @param opened what the export's opening opened, by line id; empty without an opening
   */
  public byte[] xbrl(
      List<AuditRepository.Row> rows, Map<Long, Opened> opened, String from, String to) {
    List<com.reportix.aisolate.auditreport.AuditLine> lines = new ArrayList<>();
    for (AuditRepository.Row row : reported(rows)) {
      Opened covered = opened.get(row.id());
      try {
        // An opened line is reported from what it was before sealing, so its question and answer
        // are facts; any other is reported as stored, with no text to report
        lines.add(
            com.reportix.aisolate.auditreport.AuditLine.parse(
                covered != null && covered.isOpened()
                    ? AuditLine.CANONICAL.writeValueAsString(covered.clearLine())
                    : row.body()));
      } catch (IllegalArgumentException unusable) {
        // the report's own checks are stricter than the ingest's: a verdict, a count
      }
    }
    lines.removeIf(Objects::isNull);
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    LocalDate first =
        !blank(from)
            ? day(from)
            : lines.stream().map(l -> day(l.ts())).min(Comparator.naturalOrder()).orElse(today);
    LocalDate last =
        !blank(to)
            ? day(to)
            : lines.stream()
                .map(l -> day(l.ts()))
                .filter(today::isBefore)
                .max(Comparator.naturalOrder())
                .orElse(today);
    return AuditReport.of(
            lines, new AuditReport.Period(first, last.isBefore(first) ? first : last), entity)
        .xml()
        .getBytes(StandardCharsets.UTF_8);
  }

  private static LocalDate day(String value) {
    return value.length() == 10 ? LocalDate.parse(value) : day(Instant.parse(value));
  }

  private static LocalDate day(Instant instant) {
    return LocalDate.ofInstant(instant, ZoneOffset.UTC);
  }

  /**
   * An airlock's lines as they come, one block each: plain text on A4, a new page when one is full.
   * {@code Events} counts the blocks.
   *
   * @param opened what the export's opening opened, by line id; empty without an opening
   */
  public byte[] pdf(List<AuditRepository.Row> rows, Map<Long, Opened> opened, Heading heading) {
    List<AuditRepository.Row> shown = reported(rows);
    try (Pdf pdf = new Pdf()) {
      pdf.title("AIsolate audit report");
      if (!blank(heading.space())) pdf.field("Space", heading.space());
      pdf.field("Search", blank(heading.search()) ? "none" : heading.search());
      pdf.field("Period", period(heading.from(), heading.to()));
      if (heading.opening() != null) pdf.field("Opening", String.valueOf(heading.opening()));
      pdf.field("Generated", UTC.format(heading.generated()) + " by " + heading.by());
      pdf.field("Events", String.valueOf(shown.size()));
      for (AuditRepository.Row row : shown) {
        AuditLine.Columns c = row.columns();
        Opened covered = opened.get(row.id());
        boolean open = covered != null && covered.isOpened();
        // An opened line is printed from what it was before sealing, never from its seal
        JsonNode line = open ? covered.clearLine() : JSON.readTree(row.body());
        pdf.block(
            UTC.format(c.ts()) + "    " + c.space() + " / " + c.airlock() + " / " + c.version());
        // Most lines are exchanges: a refusal or a call at the door says what it is
        if (!"exchange".equals(c.event())) pdf.field("Event", c.event());
        // A machine client asks without an e-mail: its client id says who.
        pdf.field("User", c.user() != null ? c.user() : c.client());
        // A lent call, relayed or refused, came from another airlock: no column holds which, the
        // line does
        String borrower = airlock(line.path("borrower"));
        if (borrower != null) pdf.field("Borrower", borrower);
        // A connector's call went to an outside tool server, which only the line names; an empty
        // name names none
        String toolServer = text(line.path("tool_server"));
        if (!blank(toolServer)) pdf.field("Tool server", toolServer);
        pdf.field("Outcome", c.reason() == null ? c.outcome() : c.outcome() + ", " + c.reason());
        if (open || !AuditLine.SEALED.equals(c.textMode())) {
          // Opened by the export's opening, or stored before sealing: no column holds its text,
          // the line does. A request at the door, a call it relayed or one it refused, asked no
          // question and got no answer: its call's arguments, under Tools, are its text
          if (!"tool_call".equals(c.event()) && !doorRefusal(c, line)) {
            pdf.field("Question", text(line.path("question")));
            pdf.field("Answer", text(line.path("answer")));
          }
        } else if (covered != null) {
          // Covered, and it did not open: that alone, never a part of its text
          pdf.field("Text", "cannot be opened");
        } else {
          // Only the person who asked can open the text: the report says it is sealed
          pdf.field("Text", c.textMode());
        }
        // The arguments of an opened line alone: a line stored before sealing prints its calls as
        // it always has
        pdf.field("Tools", tools(line, open));
        // Borrowed tools the exchange could not offer were no call, yet the person was told of
        // them: no column holds them, the line does. A line without any prints nothing of them
        String unavailable = unavailable(line);
        if (unavailable != null) pdf.field("Unavailable", unavailable);
        pdf.field(
            "Tokens",
            c.inputTokens() == null && c.outputTokens() == null
                ? null
                : String.format(
                    Locale.ROOT,
                    "%,d in, %,d out",
                    Objects.requireNonNullElse(c.inputTokens(), 0),
                    Objects.requireNonNullElse(c.outputTokens(), 0)));
        pdf.field(
            "Duration",
            c.durationMs() == null
                ? null
                : String.format(Locale.ROOT, "%.1f s", c.durationMs() / 1000.0));
      }
      return pdf.bytes();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * The lines the PDF and the XBRL report hold: all but a gateway's. An export within an opening
   * reads these alone for either, so its record names no gateway line the file leaves out.
   */
  public static List<AuditRepository.Row> reported(List<AuditRepository.Row> rows) {
    return rows.stream().filter(row -> !AuditLine.isGateway(row.columns().event())).toList();
  }

  private static boolean blank(String s) {
    return s == null || s.isBlank();
  }

  private static String period(String from, String to) {
    if (blank(from) && blank(to)) return "all time";
    return (blank(from) ? "the first line" : moment(from))
        + " to "
        + (blank(to) ? "now" : moment(to));
  }

  private static String moment(String value) {
    return value.length() == 10 ? value : UTC.format(Instant.parse(value));
  }

  /**
   * A refusal at the door: a refusal whose line has no question, as the AIsolate UI tells one. A
   * chat refusal keeps its question, sealed or in clear.
   */
  private static boolean doorRefusal(AuditLine.Columns c, JsonNode line) {
    return "refusal".equals(c.event()) && !line.path("question").isString();
  }

  /** The value when it is text; null for none. */
  private static String text(JsonNode value) {
    return value.isString() ? value.asString() : null;
  }

  /**
   * The airlock a line's field names, {@code <space>/<airlock>/<version>}: the one a lent call came
   * from ({@code borrower}), the one that lent a borrowed call ({@code lender}), a connector's
   * included. Null unless the field is an object whose {@code space}, {@code airlock} and {@code
   * version} are all text. The ingest stores a readable field as the pod wrote it, unchecked, so
   * any other value prints nothing, rather than a part of an airlock or a value that would read as
   * one.
   */
  private static String airlock(JsonNode field) {
    List<JsonNode> names =
        List.of(field.path("space"), field.path("airlock"), field.path("version"));
    if (!field.isObject() || !names.stream().allMatch(JsonNode::isString)) return null;
    return String.join("/", names.stream().map(JsonNode::asString).toList());
  }

  /**
   * "read_records (2 rows), read_my_records (unreachable)"; with the arguments, {@code read_records
   * {"id":3} (2 rows)} for a call that has them. A connector's call that answered passages counts
   * them in place of rows: {@code read_minute (2 passages)}. A refusal's call, which neither read a
   * row nor failed, never ran: {@code (refused)}. A borrowed call names the airlock that lent it
   * beside its outcome, and says so of a connector: {@code hr-contracts/read_headcount (4 rows,
   * lent by hr-acme/hr-contracts/v2)}, {@code archive/search_minutes (3 rows, lent by
   * records/archive/v1, a connector)}. Null without a tool call.
   */
  private static String tools(JsonNode line, boolean withArguments) {
    boolean refused = "refusal".equals(line.path("event").asString(""));
    List<String> calls = new ArrayList<>();
    for (JsonNode tool : line.path("tools")) {
      JsonNode args = tool.path("args");
      JsonNode error = tool.path("error");
      // No error named: a call that failed without a kind, or on a refusal's line one never run
      String outcome = error.isString() ? error.asString() : refused ? "refused" : "failed";
      String lender = airlock(tool.path("lender"));
      calls.add(
          tool.path("name").asString("?")
              // the arguments' JSON as opened, in its order, written as a stored line is
              + (withArguments && !args.isNull() && !args.isMissingNode()
                  ? " " + AuditLine.CANONICAL.writeValueAsString(args)
                  : "")
              + " ("
              + Objects.requireNonNullElse(returned(tool), outcome)
              + (lender == null ? "" : ", lent by " + lender + lenderKind(tool.path("lender")))
              + ")");
    }
    return calls.isEmpty() ? null : String.join(", ", calls);
  }

  /**
   * What a call returned, "2 passages" or "3 rows": its {@code passages} when a whole number, which
   * a connector's call that answered passages has in place of its rows, else its {@code rows} when
   * a whole number; null for neither, as a failed call's.
   */
  private static String returned(JsonNode tool) {
    JsonNode passages = tool.path("passages");
    if (passages.isIntegralNumber()) {
      return count(passages, "passage");
    }
    JsonNode rows = tool.path("rows");
    if (rows.isIntegralNumber()) {
      return count(rows, "row");
    }
    return null;
  }

  /**
   * "1 row", "3 rows": a whole number and what it counts. A pod's line is stored unchecked, so a
   * count beyond a long, which no long can be read from, is printed as its digits.
   */
  private static String count(JsonNode whole, String noun) {
    if (!whole.canConvertToLong()) {
      return whole.bigIntegerValue() + " " + noun + "s";
    }
    long n = whole.asLong();
    return n + " " + noun + (n == 1 ? "" : "s");
  }

  /**
   * ", a connector" after a lender whose {@code kind} is {@code connector}: the call went on to a
   * tool server outside AIsolate. Nothing for an airlock, and for any other value, which the ingest
   * stores unchecked.
   */
  private static String lenderKind(JsonNode lender) {
    return "connector".equals(text(lender.path("kind"))) ? ", a connector" : "";
  }

  /**
   * "budget/read_budget (not_lent)": each borrowed tool the exchange could not offer, and why, as
   * its line's {@code unavailable} lists them. An entry whose name and reason are not both text is
   * left out, rather than a part of one printed; null when none is left.
   */
  private static String unavailable(JsonNode line) {
    List<String> tools = new ArrayList<>();
    for (JsonNode tool : line.path("unavailable")) {
      JsonNode name = tool.path("name");
      JsonNode error = tool.path("error");
      if (name.isString() && error.isString()) {
        tools.add(name.asString() + " (" + error.asString() + ")");
      }
    }
    return tools.isEmpty() ? null : String.join(", ", tools);
  }

  /** A text cursor down A4 pages. */
  private static final class Pdf implements AutoCloseable {

    private static final float MARGIN = 50;
    private static final float WIDTH = PDRectangle.A4.getWidth() - 2 * MARGIN;
    private static final float LABEL = 70;
    private static final float SIZE = 9.5f;
    private static final float LEADING = 13;

    private final PDDocument doc = new PDDocument();
    private final PDFont bold = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
    // PDFBox's own Liberation Sans, embedded: the standard fonts know Western European text alone.
    private final PDFont text;
    private final Map<Integer, Boolean> glyphs = new HashMap<>();
    private PDPageContentStream page;
    private float y;

    Pdf() throws IOException {
      try (InputStream ttf =
          PDDocument.class.getResourceAsStream(
              "/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf")) {
        text = PDType0Font.load(doc, ttf);
      }
      doc.getDocumentInformation().setTitle("AIsolate audit report");
      newPage();
    }

    void title(String title) throws IOException {
      show(bold, 16, MARGIN, title);
      y -= 2 * LEADING;
    }

    /** An exchange's first line, after a gap; on a new page when its first lines would not fit. */
    void block(String head) throws IOException {
      y -= LEADING;
      if (y < MARGIN + 4 * LEADING) newPage();
      show(text, 11, MARGIN, head);
      y -= LEADING + 2;
    }

    /** The label, then the value wrapped beside it; a dash for none. */
    void field(String label, String value) throws IOException {
      List<String> lines = wrap(value == null ? "—" : value.strip(), WIDTH - LABEL);
      for (int i = 0; i < lines.size(); i++) {
        if (y < MARGIN) newPage();
        if (i == 0) show(bold, SIZE, MARGIN, label);
        show(text, SIZE, MARGIN + LABEL, lines.get(i));
        y -= LEADING;
      }
    }

    byte[] bytes() throws IOException {
      page.close();
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      doc.save(out);
      return out.toByteArray();
    }

    @Override
    public void close() throws IOException {
      doc.close();
    }

    private void newPage() throws IOException {
      if (page != null) page.close();
      PDPage next = new PDPage(PDRectangle.A4);
      doc.addPage(next);
      page = new PDPageContentStream(doc, next);
      y = PDRectangle.A4.getHeight() - MARGIN;
    }

    private void show(PDFont font, float size, float x, String s) throws IOException {
      page.beginText();
      page.setFont(font, size);
      page.newLineAtOffset(x, y);
      page.showText(s);
      page.endText();
    }

    /** Lines of at most {@code width} at the text size: by word, a longer word cut. */
    private List<String> wrap(String value, float width) throws IOException {
      List<String> lines = new ArrayList<>();
      for (String paragraph : printable(value).split("\n", -1)) {
        String line = "";
        for (String word : paragraph.split(" ", -1)) {
          String joined = line.isEmpty() ? word : line + " " + word;
          if (width(joined) <= width) {
            line = joined;
            continue;
          }
          if (!line.isEmpty()) lines.add(line);
          line = word;
          while (width(line) > width) {
            int cut = line.length() - 1;
            while (cut > 1 && width(line.substring(0, cut)) > width) cut--;
            lines.add(line.substring(0, cut));
            line = line.substring(cut);
          }
        }
        lines.add(line);
      }
      return lines;
    }

    private float width(String s) throws IOException {
      return text.getStringWidth(s) / 1000 * SIZE;
    }

    /**
     * What the font can draw: a tab or a control character a space; a glyph it lacks "?", or "-"
     * for a dash (the models write non-breaking hyphens).
     */
    private String printable(String value) {
      StringBuilder out = new StringBuilder();
      value
          .replace("\r\n", "\n")
          .codePoints()
          .forEach(cp -> {
            if (cp == '\n') out.append('\n');
            else if (Character.isISOControl(cp) || Character.isWhitespace(cp)) out.append(' ');
            else if (glyphs.computeIfAbsent(cp, this::drawable)) out.appendCodePoint(cp);
            else out.append(Character.getType(cp) == Character.DASH_PUNCTUATION ? '-' : '?');
          });
      return out.toString();
    }

    private boolean drawable(int codePoint) {
      try {
        text.encode(Character.toString(codePoint));
        return true;
      } catch (IllegalArgumentException | IOException missing) {
        return false;
      }
    }
  }
}
