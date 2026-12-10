package app.tessilla.plugin;

import app.tessilla.plugin.api.Program;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static app.tessilla.i18n.Texts.tr;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ProgramSessionsTest {

    @Test
    void describesTheTerminalOfAProgram() {
        var factory = ProgramSessions.of(new Program() {
            @Override
            public List<String> command() {
                return List.of("true");
            }

            @Override
            public String title() {
                return "Demo";
            }

            @Override
            public String key() {
                return "demo:tab";
            }

            @Override
            public String restartLabel() {
                return "Again";
            }
        });
        assertEquals("Demo", factory.title());
        assertEquals("demo:tab", factory.key());
        assertEquals("Again", factory.restartLabel());
        assertEquals(tr("terminalSession.restart"), ProgramSessions.of(() -> List.of("true")).restartLabel());
    }

    @Test
    void aTabOfAPluginThatIsNotLoadedKeepsItsKey() {
        var factory = ProgramSessions.unavailable("demo:tab");
        assertEquals("demo:tab", factory.key());
        var problem = assertThrows(IOException.class, () -> factory.open(80, 24, null));
        assertEquals(tr("plugins.sessionUnavailable"), problem.getMessage());
    }
}
