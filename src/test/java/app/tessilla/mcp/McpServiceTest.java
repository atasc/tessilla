package app.tessilla.mcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpServiceTest {

    @TempDir
    Path directory;

    /** As Tessilla opened twice: both read the same settings, and only the first one gets the port. */
    @Test
    void aSecondInstanceSaysThatTheFirstOneHasTheServer() throws Exception {
        var file = directory.resolve("mcp.json");
        new McpSettings(true, freePort(), true, false, McpSettings.newToken()).save(file);
        try (var first = service(file); var second = service(file)) {
            first.start();
            second.start();
            assertTrue(first.running().isPresent());
            assertEquals("", first.problem());
            assertEquals(Optional.empty(), second.running());
            assertTrue(second.problem().contains("un'altra istanza di Tessilla"), second.problem());
        }
    }

    private static McpService service(Path file) {
        // No tool is called here.
        var backend = (TessillaTools.Backend) Proxy.newProxyInstance(McpServiceTest.class.getClassLoader(),
                new Class<?>[]{TessillaTools.Backend.class}, (_, _, _) -> null);
        return new McpService(file, new McpActivity(null), backend, "test");
    }

    private static int freePort() throws Exception {
        try (var socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }
}
