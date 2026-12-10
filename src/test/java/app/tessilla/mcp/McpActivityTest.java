package app.tessilla.mcp;

import app.tessilla.files.OperationLog.Outcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpActivityTest {

    @TempDir
    Path directory;

    @Test
    void recordsEachCallInMemoryAndInAPrivateFile() throws Exception {
        var file = directory.resolve("state/mcp-activity.log");
        var activity = new McpActivity(file);
        var echo = Tool.named("echo", "Repeats").text("text", "What to repeat", true)
                .reading(arguments -> arguments.text("text") + "\nseconda riga");
        var fail = Tool.named("fail", "Fails").reading(_ -> {
            throw new ToolException("Non va");
        });
        var protocol = new McpProtocol(List.of(echo, fail), "1.0", "Test", activity);

        protocol.handle("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{"
                + "\"protocolVersion\":\"2025-06-18\",\"clientInfo\":{\"name\":\"claude-code\",\"version\":\"2.1\"}}}");
        protocol.handle("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"echo\",\"arguments\":{\"text\":\"ciao a tutti\"}}}");
        protocol.handle("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"fail\"}}");

        var entries = activity.log().entries();
        assertEquals(3, entries.size());
        assertEquals("Client collegato", entries.get(0).action());
        assertEquals("claude-code 2.1", entries.get(0).target());
        assertEquals("echo", entries.get(1).action());
        assertEquals("text=\"ciao a tutti\"", entries.get(1).target());
        assertEquals(Outcome.DONE, entries.get(1).outcome());
        assertEquals("ciao a tutti ⏎ seconda riga", entries.get(1).detail());
        assertEquals(Outcome.FAILED, entries.get(2).outcome());
        assertEquals("Non va", entries.get(2).detail());

        var lines = Files.readAllLines(file);
        assertEquals(5, lines.size(), String.join("\n", lines));
        assertTrue(lines.get(1).endsWith("→ echo text=\"ciao a tutti\""), lines.get(1));
        assertTrue(lines.get(2).contains("← echo ok "), lines.get(2));
        assertTrue(lines.get(4).contains("← fail FAILED ") && lines.get(4).endsWith(": Non va"), lines.get(4));
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file.getParent())));
    }

    @Test
    void neverWritesTheContentsOfFiles() {
        var arguments = McpProtocol.JSON.createObjectNode();
        arguments.put("connection", "c1");
        arguments.put("path", "/etc/app.conf");
        arguments.put("content", "password=segreta\n");
        arguments.put("old_text", "segreta");
        arguments.put("overwrite", true);
        var text = McpActivity.describe(arguments);
        assertEquals("connection=c1 path=/etc/app.conf content=(17 chars) old_text=(7 chars) overwrite=true", text);
        assertFalse(text.contains("segreta"));
    }

    @Test
    void keepsTheFileSmall() throws Exception {
        var file = directory.resolve("mcp-activity.log");
        Files.write(file, new byte[(int) McpActivity.MAX_FILE_BYTES + 1]);
        new McpActivity(file).note("Prova", "", false, "");
        assertEquals(1, Files.readAllLines(file).size());
        assertTrue(Files.exists(directory.resolve("mcp-activity.log.1")));
    }

    @Test
    void canStayInMemory() {
        var activity = new McpActivity(null);
        activity.note("Prova", "uno\ndue", true, "");
        assertEquals("uno ⏎ due", activity.log().entries().getFirst().target());
    }
}
