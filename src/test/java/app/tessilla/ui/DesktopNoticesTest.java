package app.tessilla.ui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DesktopNoticesTest {

  @Test
  void theTextOfAProgramIsNeitherAnOptionNorHtml() {
    assertEquals(List.of("notify-send", "--app-name=Tessilla", "--", "--help",
            "&lt;a href='x'&gt;1 &amp;amp; 2&lt;/a&gt;"),
        DesktopNotices.command("--help", "<a href='x'>1 &amp; 2</a>", Optional.empty()));
  }

  @Test
  void usesTheIconOfThePackage(@TempDir Path app) throws Exception {
    var launcher = app.resolve("bin/tessilla").toString();
    assertEquals(Optional.empty(), DesktopNotices.icon(null));
    assertEquals(Optional.empty(), DesktopNotices.icon(launcher), "a file that is missing");
    var icon = Files.createFile(Files.createDirectories(app.resolve("lib/app")).resolve("tessilla.png"));
    assertEquals(Optional.of(icon), DesktopNotices.icon(launcher));
    assertEquals(List.of("notify-send", "--app-name=Tessilla", "--icon=" + icon, "--", "a", "b"),
        DesktopNotices.command("a", "b", DesktopNotices.icon(launcher)));
  }
}
