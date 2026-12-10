package app.tessilla.files;

import app.tessilla.files.OperationLog.Outcome;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OperationLogTest {

    private final OperationLog log = new OperationLog();

    @Test
    void recordsHowOperationsEnd() throws Exception {
        assertEquals("risultato", log.get("Apri", "/a", () -> {
            assertEquals(Outcome.RUNNING, log.entries().getFirst().outcome());
            return "risultato";
        }));
        var problem = assertThrows(IOException.class, () -> log.run("Crea", "/b\n‮", () -> {
            throw new IOException("Permesso negato");
        }));
        assertEquals("Permesso negato", problem.getMessage());
        assertThrows(IllegalStateException.class, () -> log.run("Senza messaggio", "", () -> {
            throw new IllegalStateException();
        }));
        assertThrows(AssertionError.class, () -> log.run("Errore grave", "", () -> {
            throw new AssertionError();
        }));
        assertEquals(List.of(Outcome.DONE, Outcome.FAILED, Outcome.FAILED, Outcome.FAILED),
                log.entries().stream().map(OperationLog.Entry::outcome).toList());
        assertEquals("/b��", log.entries().get(1).target(), "the server chooses some of the names");
        assertEquals("Permesso negato", log.entries().get(1).detail());
        assertEquals("IllegalStateException", log.entries().get(2).detail());
        assertTrue(log.entries().getFirst().duration().compareTo(Duration.ZERO) > 0);
    }

    @Test
    void forgetsTheOldestOperationsAndKeepsTheRunningOnes() {
        var first = log.start("prima", "");
        for (int i = 0; i < OperationLog.MAX_ENTRIES; i++) {
            log.start("altra", "" + i).end(Outcome.DONE, "");
        }
        assertEquals(OperationLog.MAX_ENTRIES, log.entries().size());
        assertEquals("0", log.entries().getFirst().target());
        long version = log.version();
        first.end(Outcome.DONE, "");
        assertEquals(version, log.version(), "it was already forgotten");

        var running = log.start("in corso", "");
        log.clear();
        assertNotEquals(version, log.version());
        assertEquals(List.of("in corso"), log.entries().stream().map(OperationLog.Entry::action).toList());
        running.end(Outcome.STOPPED, "");
        assertEquals(Outcome.STOPPED, log.entries().getFirst().outcome());
    }
}
