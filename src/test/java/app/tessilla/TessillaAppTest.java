package app.tessilla;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Modifier;

import static org.junit.jupiter.api.Assertions.assertTrue;

class TessillaAppTest {

  /**
   * Otherwise the Java launcher skips it, and with it the language of the settings.
   */
  @Test
  void mainIsPublicAndStatic() throws NoSuchMethodException {
    var main = TessillaApp.class.getDeclaredMethod("main", String[].class);
    assertTrue(Modifier.isPublic(main.getModifiers()), "main must be public");
    assertTrue(Modifier.isStatic(main.getModifiers()), "main must be static");
  }

  @Test
  void theColorsOfAHostReachItsTerminalsOpenedByAddress() {
    var red = scheme("Rosso", "#ff0000");
    var blue = scheme("Blu", "#0000ff");
    var dev = host("dev", "anna", "dev.example.net", 22, null, red);
    var plain = host("plain", "anna", "plain.example.net", 22, null, null);
    var behind = host("behind", "anna", "inner.example.net", 22, dev.id(), blue);
    var twin = host("twin", "bob", "both.example.net", 2222, null, red);
    var other = host("other", "bob", "both.example.net", 2222, null, blue);
    var schemes = TessillaApp.schemesOf(List.of(dev, plain, behind, twin, other));

    assertEquals(red, schemes.get(app.tessilla.profile.SessionCatalog.keyOf(dev)));
    assertEquals(red, schemes.get("ssh:anna@[dev.example.net]:22"));
    assertNull(schemes.get("ssh:anna@[plain.example.net]:22"));
    // Reached through another host: an address of its own would be a different machine.
    assertEquals(blue, schemes.get(app.tessilla.profile.SessionCatalog.keyOf(behind)));
    assertNull(schemes.get("ssh:anna@[inner.example.net]:22"));
    // Two hosts with different colors at the same address: neither wins.
    assertNull(schemes.get("ssh:bob@[both.example.net]:2222"));
    assertEquals(blue, schemes.get(app.tessilla.profile.SessionCatalog.keyOf(other)));
  }

  private static app.tessilla.settings.TerminalColors scheme(String name, String color) {
    return new app.tessilla.settings.TerminalColors(name, "#ffffff", "#000000", color,
        java.util.Collections.nCopies(app.tessilla.settings.TerminalColors.COLORS, color));
  }

  private static app.tessilla.profile.HostProfile host(String name, String user, String address, int port,
                                                       java.util.UUID jump,
                                                       app.tessilla.settings.TerminalColors colors) {
    return new app.tessilla.profile.HostProfile(java.util.UUID.randomUUID(), name, "", address, port, user,
        app.tessilla.ssh.AuthMethod.AUTO, "", jump, null, List.of(), null, null, "", colors);
  }
}
