package app.tessilla.files;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PathCompletionTest {

  @Test
  void splitsWhereTheLastFolderEnds() {
    assertEquals(new PathCompletion("/", ""), PathCompletion.of("/", "/"));
    assertEquals(new PathCompletion("/var/", "ww"), PathCompletion.of("  /var/ww", "/"));
    assertEquals(new PathCompletion("/var/www/", ""), PathCompletion.of("/var/www/", "/"));
    assertEquals(new PathCompletion("~/", "il mio "), PathCompletion.of("~/il mio ", "/"));
    assertEquals(new PathCompletion("", "doc"), PathCompletion.of("doc", "/"));
    assertEquals(new PathCompletion("", ""), PathCompletion.of("", "/"));
    // Elsewhere a backslash is a character like the others.
    assertEquals(new PathCompletion("/a/", "b\\c"), PathCompletion.of("/a/b\\c", "/"));
    assertEquals(new PathCompletion("C:\\Users/", "an"), PathCompletion.of("C:\\Users/an", "\\/"));
  }

  @Test
  void suggestsTheNamesThatStartInTheSameWay() {
    var folders = List.of("web", ".git", "Documenti", "docs", ".docker", "a\nb");
    assertEquals(List.of("docs", "Documenti"), new PathCompletion("/", "DOC").matches(folders));
    assertEquals(List.of("docs", "Documenti", "web"), new PathCompletion("/", "").matches(folders));
    assertEquals(List.of(".docker", ".git"), new PathCompletion("/", ".").matches(folders));
    assertEquals(List.of(), new PathCompletion("/", "x").matches(folders));
  }
}
