package app.tessilla.importing;

import app.tessilla.ssh.AuthMethod;
import app.tessilla.ssh.PortForward;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(30)
class SshConfigReaderTest {

    private static final String USER = System.getProperty("user.name");

    @TempDir
    Path home;

    private Path config;

    @BeforeEach
    void setUp() throws Exception {
        Files.createDirectories(home.resolve(".ssh/conf.d"));
        config = home.resolve(".ssh/config");
    }

    /** {@code ssh -G} prints the options that OpenSSH would use, without connecting. */
    @Test
    @EnabledIf("hasOpenSsh")
    void agreesWithOpenSsh() throws Exception {
        Files.writeString(home.resolve("base.conf"), """
                Host incluso
                    HostName incluso.test
                    Port 2201
                """);
        Files.writeString(home.resolve("z.conf"), """
                User da-inclusione
                Host web*
                    Port 9999
                """);
        Files.writeString(config, """
                # Commento iniziale
                Include %1$s/base.conf
                Include %1$s/manca*.conf

                host web web2 !escluso
                    HOSTNAME=%%h.esempio.test
                    Port = 2222
                    User "anna"
                    IdentityFile /chiavi/%%r_%%n_%%p
                    IdentityFile /chiavi/seconda
                    LocalForward 8080 db.test:5432
                    LocalForward 127.0.0.1:8081 [::1]:80
                    RemoteForward 9000 127.0.0.1:3000
                    DynamicForward 1080
                    ProxyJump bastion

                Host bastion
                    HostName 192.0.2.10   # commento in fondo
                    User admin

                Host esplicito
                    ProxyJump capo@bastion:2022

                Host sei
                    HostName 2001:db8::1

                Host condizionato
                    Include %1$s/z.conf

                Host *.interno !segreto.interno
                    User interno

                Host db.interno segreto.interno
                    Port 2300

                Match all
                    Port 2400

                Host *
                    User predefinito
                    Port 2500
                """.formatted(home));
        var result = read();
        assertEquals(List.of("incluso", "web", "web2", "bastion", "esplicito", "sei", "condizionato",
                        "db.interno", "segreto.interno"),
                result.hosts().stream().map(ImportedHost::key).filter(key -> !key.startsWith("jump:")).toList());
        for (var host : result.hosts()) {
            if (host.key().startsWith("jump:")) {
                continue;
            }
            var expected = openSsh(host.key());
            assertEquals(expected.get("hostname").getFirst(), host.host(), host.key());
            assertEquals(expected.get("port").getFirst(), Integer.toString(host.port()), host.key());
            assertEquals(expected.get("user").getFirst(), host.user(), host.key());
            if (!host.keyFile().isEmpty()) {
                var file = expected.get("identityfile").getFirst()
                        .replace("%r", host.user()).replace("%n", host.key())
                        .replace("%p", Integer.toString(host.port()));
                assertEquals(file, host.keyFile(), host.key());
            }
            assertEquals(expected.getOrDefault("proxyjump", List.of("")).getFirst(),
                    host.jumpKey().replace("jump:", ""), host.key());
            assertEquals(expected.getOrDefault("localforward", List.of()).size(),
                    count(host, PortForward.Kind.LOCAL), host.key());
            assertEquals(expected.getOrDefault("remoteforward", List.of()).size(),
                    count(host, PortForward.Kind.REMOTE), host.key());
            assertEquals(expected.getOrDefault("dynamicforward", List.of()).size(),
                    count(host, PortForward.Kind.DYNAMIC), host.key());
        }
        var web = find(result, "web");
        assertEquals("/chiavi/anna_web_2222", web.keyFile());
        assertTrue(web.notes().getFirst().contains("solo la prima"));
        assertEquals(List.of("Locale 127.0.0.1:8080 → db.test:5432", "Locale 127.0.0.1:8081 → [::1]:80",
                        "Remota 127.0.0.1:9000 → 127.0.0.1:3000", "SOCKS 127.0.0.1:1080"),
                web.forwards().stream().map(PortForward::label).toList());
        var jump = find(result, "jump:capo@bastion:2022");
        assertEquals("192.0.2.10", jump.host());
        assertEquals("capo", jump.user());
        assertEquals(2022, jump.port());
    }

    @Test
    void neverRunsCommandsAndNeverAvoidsAProxy() throws Exception {
        var proof = home.resolve("eseguito");
        Files.writeString(config, """
                Host proxy
                    ProxyCommand touch %1$s
                Host proxy-e-jump
                    ProxyJump bastion
                    ProxyCommand touch %1$s
                Host proxy-spento
                    ProxyCommand none
                Host bastion
                    HostName bastion.test
                Match exec "touch %1$s"
                    User sbagliato
                Match host bastion
                    User sbagliato
                """.formatted(proof));
        var result = read();
        assertFalse(Files.exists(proof), "a command was executed");
        assertEquals(List.of("proxy-spento", "bastion"), keys(result));
        assertEquals(USER, find(result, "bastion").user());
        assertEquals(2, result.warnings().stream().filter(text -> text.contains("ProxyCommand")).count());
        assertTrue(result.warnings().stream().anyMatch(text -> text.contains("Match")));
    }

    @Test
    void leavesOutHostsWhoseJumpHostsCannotBeUsed() throws Exception {
        Files.writeString(config, """
                Host a
                    ProxyJump b
                Host b
                    ProxyJump c
                Host c
                Host doppio
                    ProxyJump c,b
                Host se-stesso
                    ProxyJump se-stesso
                Host perso
                    ProxyJump proxy
                Host proxy
                    ProxyCommand nc %h %p
                Host giro1
                    ProxyJump x@giro2
                Host giro2
                    ProxyJump y@giro1
                Host diretto
                    ProxyJump none
                Host url
                    ProxyJump ssh://c:22
                """);
        var result = read();
        assertEquals(List.of("b", "c", "diretto"), keys(result));
        for (var name : List.of("a", "doppio", "se-stesso", "perso", "proxy", "giro1", "giro2", "url")) {
            assertTrue(result.warnings().stream().anyMatch(text -> text.startsWith(name + " non")), name);
        }
        for (var host : result.hosts()) {
            assertTrue(host.jumpKey().isEmpty() || find(result, host.jumpKey()).jumpKey().isEmpty(), host.key());
        }
    }

    @Test
    void includesFilesInOrderWithTheirConditions() throws Exception {
        Files.writeString(home.resolve(".ssh/conf.d/20.conf"), "Host due\n  Port 22\nHost uno\n  Port 2\n");
        Files.writeString(home.resolve(".ssh/conf.d/10.conf"), "Host uno\n  Port 1\n");
        Files.writeString(home.resolve(".ssh/conf.d/.nascosto.conf"), "Host nascosto\n");
        Files.writeString(home.resolve(".ssh/solo-web"), "Host web\n  User w\nHost altro\n");
        Files.writeString(config, """
                Include conf.d/*.conf ${VARIABILE}/x
                Include ~/.ssh/conf.d/manca
                Host web
                    Include solo-web
                """);
        var result = read();
        // "altro" is declared where only "web" is considered, so it is not a host.
        assertEquals(List.of("uno", "due", "web"), keys(result));
        assertEquals(1, find(result, "uno").port());
        assertEquals("w", find(result, "web").user());
        assertTrue(result.warnings().stream().anyMatch(text -> text.contains("variabile")));

        Files.writeString(config, "Include config\n");
        assertThrows(IOException.class, this::read);
        Files.write(config, new byte[1024 * 1024 + 1]);
        assertThrows(IOException.class, this::read);
        assertThrows(IOException.class, () -> SshConfigReader.read(home.resolve("manca"), home, USER));
    }

    @Test
    void reportsWhatItCannotRepresent() throws Exception {
        Files.writeString(config, """
                Host solo-chiave
                    IdentitiesOnly yes
                    IdentityFile ~/.ssh/chiave con spazi
                    IdentityFile "~/.ssh/chiave con spazi"
                Host variabile
                    IdentityFile ${HOME}/chiave
                    IdentityFile none
                Host token
                    HostName %k.test
                Host porta
                    Port ssh
                Host -oProxyCommand=x
                Host socket
                    LocalForward /tmp/a.sock /tmp/b.sock
                    RemoteForward 1080
                    LocalForward *:8080 web:80
                Host
                """);
        var result = read();
        assertEquals(List.of("solo-chiave", "variabile", "socket"), keys(result));
        var key = find(result, "solo-chiave");
        assertEquals(AuthMethod.KEY, key.auth());
        assertEquals("", find(result, "variabile").keyFile());
        assertEquals(1, find(result, "variabile").notes().size());
        var socket = find(result, "socket");
        assertEquals(2, socket.notes().size());
        assertTrue(socket.forwards().getFirst().reachableByOthers(), "an asterisk means every interface");
        for (var name : List.of("token", "porta", "-oProxyCommand=x")) {
            assertTrue(result.warnings().stream().anyMatch(text -> text.startsWith(name + " non")), name);
        }
        assertTrue(result.warnings().stream().anyMatch(text -> text.contains("non ha un valore")));
    }

    @Test
    void splitsLinesAndMatchesPatterns() {
        assertEquals(List.of("Port", "22"), SshConfigReader.split("  Port = 22  # nota"));
        assertEquals(List.of("Port", "22"), SshConfigReader.split("Port=22"));
        assertEquals(List.of("User", "a b", "c"), SshConfigReader.split("User \"a b\" c"));
        assertEquals(List.of("X", "a=b"), SshConfigReader.split("X a=b"));
        assertEquals(List.of(), SshConfigReader.split("   # solo un commento"));
        assertTrue(SshConfigReader.matchesPattern("*.te?t", "a.b.test"));
        assertTrue(SshConfigReader.matchesPattern("*", ""));
        assertFalse(SshConfigReader.matchesPattern("?", ""));
        assertFalse(SshConfigReader.matchesPattern("web", "web2"));
        assertFalse(SshConfigReader.matchesPattern("*a".repeat(50) + "b", "a".repeat(5_000)), "must also be fast");
    }

    static boolean hasOpenSsh() {
        return Files.isExecutable(Path.of("/usr/bin/ssh"));
    }

    private ImportResult read() throws IOException {
        return SshConfigReader.read(config, home, USER);
    }

    private Map<String, List<String>> openSsh(String host) throws Exception {
        var process = new ProcessBuilder("/usr/bin/ssh", "-G", "-F", config.toString(), host)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        var options = new HashMap<String, List<String>>();
        for (var line : new String(process.getInputStream().readAllBytes()).split("\n")) {
            var parts = line.split(" ", 2);
            if (parts.length == 2) {
                options.computeIfAbsent(parts[0], _ -> new ArrayList<>()).add(parts[1]);
            }
        }
        assertTrue(process.waitFor(10, TimeUnit.SECONDS));
        assertEquals(0, process.exitValue(), host);
        return options;
    }

    private static long count(ImportedHost host, PortForward.Kind kind) {
        return host.forwards().stream().filter(forward -> forward.kind() == kind).count();
    }

    private static List<String> keys(ImportResult result) {
        return result.hosts().stream().map(ImportedHost::key).filter(key -> !key.startsWith("jump:")).toList();
    }

    private static ImportedHost find(ImportResult result, String key) {
        return result.hosts().stream().filter(host -> host.key().equals(key)).findFirst().orElseThrow();
    }
}
