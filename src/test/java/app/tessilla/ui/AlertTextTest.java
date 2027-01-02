package app.tessilla.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AlertTextTest {

  @Test
  void theTextOfANotificationIsShortAndPlain() {
    assertEquals("Fine: tutto bene", TerminalPane.alertText(" Fine ", "tutto\n  bene"));
    assertEquals("solo il testo", TerminalPane.alertText("", "solo il testo"));
    assertEquals("Il programma ha mandato una notifica", TerminalPane.alertText("", " \n"));
    assertEquals("a\ufffdb", TerminalPane.alertText("a\u202eb", ""));
    assertEquals("😀".repeat(300) + "…", TerminalPane.alertText("", "😀".repeat(301)));
  }
}
