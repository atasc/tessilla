package app.tessilla.ui;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DesktopNoticesTest {

  @Test
  void theTextOfAProgramIsNeitherAnOptionNorHtml() {
    assertEquals(List.of("notify-send", "--app-name=Tessilla", "--hint=string:desktop-entry:tessilla-tessilla", "--", "--help",
            "&lt;a href='x'&gt;1 &amp;amp; 2&lt;/a&gt;"),
        DesktopNotices.command("--help", "<a href='x'>1 &amp; 2</a>"));
  }
}
