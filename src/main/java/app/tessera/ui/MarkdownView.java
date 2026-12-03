package app.tessera.ui;

import javafx.scene.Node;
import javafx.scene.control.TextArea;
import javafx.scene.layout.VBox;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Shows the Markdown that Claude writes: paragraphs, headings, lists, quotes, code and tables, with
 * bold, italics and inline code. Code can be selected and copied; tables keep their columns with a
 * fixed-width font. Anything else is shown as it is.
 */
final class MarkdownView extends VBox {

    private static final Pattern FENCE = Pattern.compile("^\\s*(```|~~~)");
    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.*)$");
    private static final Pattern BULLET = Pattern.compile("^(\\s*)[-*+]\\s+(.*)$");
    private static final Pattern NUMBERED = Pattern.compile("^(\\s*)(\\d+[.)])\\s+(.*)$");
    private static final Pattern INLINE = Pattern.compile("`([^`]+)`|\\*\\*(.+?)\\*\\*|__(.+?)__|\\*([^*\\s][^*]*)\\*");
    private static final int MAX_CODE_ROWS = 24;

    private String source = "";

    MarkdownView() {
        getStyleClass().add("markdown");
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
        getChildren().setAll(render(text));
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
        var matcher = INLINE.matcher(text);
        int last = 0;
        while (matcher.find()) {
            if (matcher.start() > last) {
                flow.getChildren().add(styled(text.substring(last, matcher.start()), "md-text"));
            }
            if (matcher.group(1) != null) {
                flow.getChildren().add(styled(matcher.group(1), "md-code"));
            } else if (matcher.group(2) != null || matcher.group(3) != null) {
                flow.getChildren().add(styled(matcher.group(2) != null ? matcher.group(2) : matcher.group(3), "md-bold"));
            } else {
                flow.getChildren().add(styled(matcher.group(4), "md-italic"));
            }
            last = matcher.end();
        }
        if (last < text.length()) {
            flow.getChildren().add(styled(text.substring(last), "md-text"));
        }
        return flow;
    }

    private static Text styled(String text, String style) {
        var node = new Text(text);
        node.getStyleClass().add(style);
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
        return area;
    }

    /** Drops the line under the header and lines up the columns. */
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
