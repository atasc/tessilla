package app.tessilla.assistant;

import javafx.animation.PauseTransition;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.TextArea;
import javafx.scene.control.Tooltip;
import javafx.scene.input.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Path;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;
import javafx.util.Duration;
import org.kordamp.ikonli.fontawesome6.FontAwesomeSolid;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static app.tessilla.assistant.Strings.tr;

/**
 * Shows the Markdown that Claude writes: paragraphs, headings, lists, quotes, code and tables, with
 * bold, italics and inline code. Tables keep their columns with a fixed-width font; anything else is
 * shown as it is. Text can be selected with the mouse, also across paragraphs, and copied with the
 * usual shortcut; code blocks have their own selection.
 */
final class MarkdownView extends VBox {

  /**
   * A place in the text: a block, and a character in it.
   */
  private record Place(int block, int index) implements Comparable<Place> {

    @Override
    public int compareTo(Place other) {
      return block != other.block ? Integer.compare(block, other.block) : Integer.compare(index, other.index);
    }
  }

  private static final Pattern FENCE = Pattern.compile("^\\s*(```|~~~)");
  private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.*)$");
  private static final Pattern BULLET = Pattern.compile("^(\\s*)[-*+]\\s+(.*)$");
  private static final Pattern NUMBERED = Pattern.compile("^(\\s*)(\\d+[.)])\\s+(.*)$");
  private static final Pattern INLINE = Pattern.compile("`([^`]+)`|\\*\\*(.+?)\\*\\*|__(.+?)__|\\*([^*\\s][^*]*)\\*"
      + "|\\[([^\\]]+)]\\(([^)\\s]+)\\)|(" + Links.WEB.pattern() + ")", Pattern.CASE_INSENSITIVE);
  /**
   * Opens the links that Claude writes; tests change it.
   */
  static Consumer<String> opener = Links::open;
  private static final int MAX_CODE_ROWS = 24;
  private static final KeyCombination COPY = new KeyCodeCombination(KeyCode.C, KeyCombination.SHORTCUT_DOWN);
  private static final KeyCombination COPY_INSERT = new KeyCodeCombination(KeyCode.INSERT, KeyCombination.SHORTCUT_DOWN);
  private static final KeyCombination SELECT_ALL = new KeyCodeCombination(KeyCode.A, KeyCombination.SHORTCUT_DOWN);

  private String source = "";
  /**
   * Paragraphs and code blocks, in order.
   */
  private final List<Node> blocks = new ArrayList<>();
  private final Map<TextFlow, Path> highlights = new HashMap<>();
  private Place anchor;
  private Place caret;

  MarkdownView() {
    getStyleClass().add("markdown");
    addEventHandler(MouseEvent.MOUSE_PRESSED, event -> {
      if (event.getButton() != MouseButton.PRIMARY || insideCode(event)) {
        return;
      }
      requestFocus();
      var place = placeAt(event.getSceneX(), event.getSceneY());
      if (event.getClickCount() == 2 && place != null) {
        selectWord(place);
      } else if (event.getClickCount() >= 3 && place != null) {
        select(new Place(place.block(), 0), new Place(place.block(), length(place.block())));
      } else if (event.isShiftDown() && anchor != null && place != null) {
        select(anchor, place);
      } else {
        select(place, place);
      }
    });
    addEventHandler(MouseEvent.MOUSE_DRAGGED, event -> {
      if (event.getButton() == MouseButton.PRIMARY && anchor != null && !insideCode(event)) {
        var place = placeAt(event.getSceneX(), event.getSceneY());
        if (place != null) {
          select(anchor, place);
        }
      }
    });
    addEventHandler(KeyEvent.KEY_PRESSED, event -> {
      if (COPY.match(event) || COPY_INSERT.match(event)) {
        copy();
        event.consume();
      } else if (SELECT_ALL.match(event)) {
        selectAll();
        event.consume();
      }
    });
  }

  /**
   * A message of the user: lines as they are, without Markdown.
   */
  static MarkdownView plain(String text) {
    var view = new MarkdownView();
    view.source = text;
    var nodes = new ArrayList<Node>();
    for (var line : text.replace("\r\n", "\n").split("\n", -1)) {
      var flow = new TextFlow(styled(line, "md-text"));
      flow.getStyleClass().add("md-paragraph");
      nodes.add(flow);
    }
    view.show(nodes);
    return view;
  }

  MarkdownView(String text) {
    this();
    setText(text);
  }

  String text() {
    return source;
  }

  void setText(String text) {
    source = text;
    show(render(text));
  }

  private void show(List<Node> nodes) {
    getChildren().setAll(nodes);
    blocks.clear();
    highlights.clear();
    anchor = null;
    caret = null;
    for (var node : nodes) {
      blocks.add(node);
      if (node instanceof TextFlow flow) {
        // Behind the text, and outside its layout.
        var path = new Path();
        path.setManaged(false);
        path.getStyleClass().add("md-selection");
        flow.getChildren().addFirst(path);
        flow.setCursor(Cursor.TEXT);
        highlights.put(flow, path);
      }
    }
  }

  /**
   * The selected text, or an empty string.
   */
  String selectedText() {
    if (anchor == null || anchor.equals(caret)) {
      return "";
    }
    var start = min(anchor, caret);
    var end = max(anchor, caret);
    var text = new StringBuilder();
    for (int block = start.block(); block <= end.block(); block++) {
      var whole = textOf(blocks.get(block));
      int from = block == start.block() ? start.index() : 0;
      int to = block == end.block() ? end.index() : whole.length();
      if (block > start.block()) {
        text.append('\n');
      }
      text.append(whole, Math.min(from, whole.length()), Math.min(to, whole.length()));
    }
    return text.toString();
  }

  void clearSelection() {
    if (anchor != null) {
      select(null, null);
    }
  }

  void selectAll() {
    if (!blocks.isEmpty()) {
      select(new Place(0, 0), new Place(blocks.size() - 1, length(blocks.size() - 1)));
    }
  }

  private void copy() {
    var text = selectedText();
    if (!text.isEmpty()) {
      var content = new ClipboardContent();
      content.putString(text);
      Clipboard.getSystemClipboard().setContent(content);
    }
  }

  private void select(Place from, Place to) {
    anchor = from;
    caret = to;
    var start = from == null ? null : min(from, to);
    var end = from == null ? null : max(from, to);
    for (int block = 0; block < blocks.size(); block++) {
      if (!(blocks.get(block) instanceof TextFlow flow)) {
        continue;
      }
      var path = highlights.get(flow);
      if (start == null || block < start.block() || block > end.block() || start.equals(end)) {
        path.getElements().clear();
        continue;
      }
      int first = block == start.block() ? start.index() : 0;
      int last = block == end.block() ? end.index() : length(block);
      path.getElements().setAll(flow.getRangeShape(first, last, true));
    }
  }

  private void selectWord(Place place) {
    var text = textOf(blocks.get(place.block()));
    int start = Math.min(place.index(), text.length());
    int end = start;
    while (start > 0 && Character.isLetterOrDigit(text.charAt(start - 1))) {
      start--;
    }
    while (end < text.length() && Character.isLetterOrDigit(text.charAt(end))) {
      end++;
    }
    select(new Place(place.block(), start), new Place(place.block(), end));
  }

  /**
   * The place under a point; above or below the text, its start or its end.
   */
  private Place placeAt(double sceneX, double sceneY) {
    if (blocks.isEmpty()) {
      return null;
    }
    for (int block = 0; block < blocks.size(); block++) {
      var node = blocks.get(block);
      var bounds = node.localToScene(node.getLayoutBounds());
      if (sceneY < bounds.getMinY()) {
        // Between two blocks, or above the first one.
        return new Place(block, 0);
      }
      if (sceneY <= bounds.getMaxY()) {
        if (node instanceof TextFlow flow) {
          var local = flow.sceneToLocal(sceneX, sceneY);
          return new Place(block, Math.min(flow.getHitInfo(local).getInsertionIndex(), length(block)));
        }
        return new Place(block, sceneY < bounds.getCenterY() ? 0 : length(block));
      }
    }
    return new Place(blocks.size() - 1, length(blocks.size() - 1));
  }

  private int length(int block) {
    return textOf(blocks.get(block)).length();
  }

  /**
   * The characters of a block, as the text flow counts them.
   */
  private static String textOf(Node block) {
    return switch (block) {
      case TextFlow flow -> flow.getChildren().stream().filter(Text.class::isInstance)
          .map(node -> ((Text) node).getText()).collect(Collectors.joining());
      case TextArea area -> area.getText();
      case HBox box -> box.getChildren().stream().filter(TextArea.class::isInstance).findFirst()
          .map(MarkdownView::textOf).orElse("");
      default -> "";
    };
  }

  private boolean insideCode(MouseEvent event) {
    for (var node = event.getPickResult().getIntersectedNode(); node != null && node != this;
         node = node.getParent()) {
      // Code blocks have their own selection, and their button its own clicks.
      if (node instanceof TextArea || node instanceof ButtonBase) {
        return true;
      }
    }
    return false;
  }

  private static Place min(Place a, Place b) {
    return a.compareTo(b) <= 0 ? a : b;
  }

  private static Place max(Place a, Place b) {
    return a.compareTo(b) <= 0 ? b : a;
  }

  static List<Node> render(String text) {
    var nodes = new ArrayList<Node>();
    var lines = text.replace("\r\n", "\n").split("\n", -1);
    var paragraph = new StringBuilder();
    for (int i = 0; i < lines.length; i++) {
      var line = lines[i];
      if (FENCE.matcher(line).find()) {
        flush(paragraph, nodes);
        var fence = line.strip().substring(0, 3);
        var code = new StringBuilder();
        i++;
        while (i < lines.length && !lines[i].strip().startsWith(fence)) {
          code.append(code.isEmpty() ? "" : "\n").append(lines[i]);
          i++;
        }
        nodes.add(code(code.toString()));
        continue;
      }
      if (line.strip().startsWith("|")) {
        flush(paragraph, nodes);
        var table = new StringBuilder(line.strip());
        while (i + 1 < lines.length && lines[i + 1].strip().startsWith("|")) {
          table.append('\n').append(lines[++i].strip());
        }
        nodes.add(table(table.toString()));
        continue;
      }
      var heading = HEADING.matcher(line);
      var bullet = BULLET.matcher(line);
      var numbered = NUMBERED.matcher(line);
      if (line.isBlank()) {
        flush(paragraph, nodes);
      } else if (heading.matches()) {
        flush(paragraph, nodes);
        var flow = flow(heading.group(2), "md-heading");
        nodes.add(flow);
      } else if (bullet.matches()) {
        flush(paragraph, nodes);
        nodes.add(item("•", bullet.group(2), bullet.group(1).length()));
      } else if (numbered.matches()) {
        flush(paragraph, nodes);
        nodes.add(item(numbered.group(2), numbered.group(3), numbered.group(1).length()));
      } else if (line.strip().startsWith(">")) {
        flush(paragraph, nodes);
        nodes.add(flow(line.strip().substring(1).strip(), "md-quote"));
      } else if (line.strip().matches("^(-{3,}|\\*{3,}|_{3,})$")) {
        flush(paragraph, nodes);
      } else {
        paragraph.append(paragraph.isEmpty() ? "" : " ").append(line.strip());
      }
    }
    flush(paragraph, nodes);
    return nodes;
  }

  private static void flush(StringBuilder paragraph, List<Node> nodes) {
    if (!paragraph.isEmpty()) {
      nodes.add(flow(paragraph.toString(), "md-paragraph"));
      paragraph.setLength(0);
    }
  }

  private static Node item(String mark, String text, int indent) {
    var flow = flow(text, "md-item");
    flow.getChildren().addFirst(styled(mark + "  ", "md-mark"));
    flow.setStyle("-fx-padding: 0 0 0 " + (8 + indent * 6) + ";");
    return flow;
  }

  private static TextFlow flow(String text, String style) {
    var flow = new TextFlow();
    flow.getStyleClass().add(style);
    inline(text, flow.getChildren(), null);
    return flow;
  }

  /**
   * @param bold whether the text is inside bold text, which can hold code and italics
   */
  private static void inline(String text, List<Node> nodes, String bold) {
    var matcher = INLINE.matcher(text);
    int last = 0;
    while (matcher.find()) {
      if (matcher.start() > last) {
        nodes.add(styled(text.substring(last, matcher.start()), bold == null ? "md-text" : bold));
      }
      if (matcher.group(1) != null) {
        var code = styled(matcher.group(1), "md-code", bold);
        Links.target(matcher.group(1), ClaudeCode.home()).ifPresent(target -> link(code, target));
        nodes.add(code);
      } else if (matcher.group(5) != null) {
        var label = styled(matcher.group(5), bold == null ? "md-text" : bold);
        Links.target(matcher.group(6), ClaudeCode.home()).ifPresent(target -> link(label, target));
        nodes.add(label);
      } else if (matcher.group(7) != null) {
        var address = Links.trimEnd(matcher.group(7));
        var label = styled(address, bold == null ? "md-text" : bold);
        link(label, address);
        nodes.add(label);
        last = matcher.start(7) + address.length();
        continue;
      } else if (matcher.group(2) != null || matcher.group(3) != null) {
        inline(matcher.group(2) != null ? matcher.group(2) : matcher.group(3), nodes, "md-bold");
      } else {
        nodes.add(styled(matcher.group(4), "md-italic", bold));
      }
      last = matcher.end();
    }
    if (last < text.length()) {
      nodes.add(styled(text.substring(last), bold == null ? "md-text" : bold));
    }
  }

  /**
   * Opens the target with a click, but not at the end of a selection made with the mouse.
   */
  private static void link(Text text, String target) {
    text.getStyleClass().add("md-link");
    text.setCursor(Cursor.HAND);
    text.setOnMouseClicked(event -> {
      if (event.getButton() == MouseButton.PRIMARY && event.isStillSincePress() && event.getClickCount() == 1) {
        opener.accept(target);
      }
    });
    Tooltip.install(text, new Tooltip(target));
  }

  private static Text styled(String text, String style, String... more) {
    var node = new Text(text);
    node.getStyleClass().add(style);
    for (var extra : more) {
      if (extra != null) {
        node.getStyleClass().add(extra);
      }
    }
    return node;
  }

  private static Node code(String text) {
    var area = new TextArea(text);
    area.setEditable(false);
    area.setWrapText(false);
    area.getStyleClass().add("md-code-block");
    int rows = (int) text.lines().count();
    area.setPrefRowCount(Math.max(1, Math.min(rows, MAX_CODE_ROWS)));
    area.setMinHeight(USE_PREF_SIZE);
    var copy = Icons.button(FontAwesomeSolid.COPY, null, tr("claudePane.copy"), () -> {
    });
    copy.getStyleClass().add("md-copy");
    copy.setFocusTraversable(false);
    var copied = new PauseTransition(Duration.seconds(1.5));
    copied.setOnFinished(_ -> copy.setGraphic(Icons.icon(FontAwesomeSolid.COPY)));
    copy.setOnAction(_ -> {
      var content = new ClipboardContent();
      content.putString(text);
      Clipboard.getSystemClipboard().setContent(content);
      copy.setGraphic(Icons.icon(FontAwesomeSolid.CHECK));
      copied.playFromStart();
    });
    // Beside the code, not over it: long lines and the scroll bar stay readable.
    var box = new HBox(4, area, copy);
    box.getStyleClass().add("md-code-box");
    box.setAlignment(Pos.TOP_LEFT);
    HBox.setHgrow(area, Priority.ALWAYS);
    area.setMaxWidth(Double.MAX_VALUE);
    area.setMinWidth(0);
    return box;
  }

  /**
   * Drops the line under the header and lines up the columns.
   */
  private static Node table(String text) {
    var rows = new ArrayList<List<String>>();
    for (var line : text.split("\n")) {
      var cells = new ArrayList<String>();
      var inner = line.strip();
      inner = inner.substring(1, inner.endsWith("|") && inner.length() > 1 ? inner.length() - 1 : inner.length());
      for (var cell : inner.split("\\|", -1)) {
        cells.add(cell.strip().replace("**", "").replace("`", ""));
      }
      if (cells.stream().allMatch(cell -> cell.matches(":?-{2,}:?"))) {
        continue;
      }
      rows.add(cells);
    }
    int columns = rows.stream().mapToInt(List::size).max().orElse(0);
    var widths = new int[columns];
    rows.forEach(row -> {
      for (int c = 0; c < row.size(); c++) {
        widths[c] = Math.max(widths[c], row.get(c).length());
      }
    });
    var aligned = new StringBuilder();
    for (int r = 0; r < rows.size(); r++) {
      var row = rows.get(r);
      for (int c = 0; c < row.size(); c++) {
        aligned.append(c == 0 ? "" : "  ").append(row.get(c))
            .append(" ".repeat(c == row.size() - 1 ? 0 : widths[c] - row.get(c).length()));
      }
      if (r == 0 && rows.size() > 1) {
        aligned.append('\n').append("─".repeat(java.util.Arrays.stream(widths).sum() + 2 * (columns - 1)));
      }
      aligned.append(r == rows.size() - 1 ? "" : "\n");
    }
    return code(aligned.toString());
  }
}
