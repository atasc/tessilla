package app.tessilla.importing;

import app.tessilla.profile.ProfileStore;
import app.tessilla.ssh.AuthMethod;
import app.tessilla.ssh.PortForward;
import app.tessilla.vault.Credential.PasswordCredential;
import app.tessilla.vault.TestVaults;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class TabbyConfigTest {

    /** Passphrase of the files in the test resources, made with Python and OpenSSL from invented data. */
    private static final String PASSPHRASE = "passphrase-di-prova-è";
    private static final String MASTER = "password-principale";

    @TempDir
    Path directory;

    @Test
    void appliesDefaultsGroupsAndOptions() throws Exception {
        var result = read("""
                version: 8
                profileDefaults:
                  ssh:
                    options: {user: predefinito, port: 2200}
                groups:
                  - {id: g1, name: Lavoro}
                  - id: g2
                    name: Server
                    parentGroupId: g1
                    defaults: {ssh: {options: {user: del-gruppo}}}
                  - {id: g3, name: Giro, parentGroupId: g4}
                  - {id: g4, name: Tondo, parentGroupId: g3}
                profiles:
                  - {type: local, name: Bash}
                  - {type: ssh, name: Modello, isTemplate: true, options: {host: modello.test}}
                  - {type: ssh, id: a, name: Uno, options: {host: uno.test}}
                  - {type: ssh, id: b, name: Due, group: g2, options: {host: due.test}}
                  - type: ssh
                    id: c
                    name: Tre
                    group: g2
                    options:
                      host: tre.test
                      port: 22
                      user: anna
                      auth: publicKey
                      privateKeys: ['file:///chiavi/%r@%h', 'vault://123', '~/.ssh/altra']
                      reuseSession: false
                      agentForward: true
                      x11: true
                      scripts: [{expect: x, send: y}]
                      jumpHost: a
                      forwardedPorts:
                        - {type: Local, host: 127.0.0.1, port: 8080, targetAddress: db.test, targetPort: 5432}
                        - {type: Remote, host: 0.0.0.0, port: 9000, targetAddress: 127.0.0.1, targetPort: 80}
                        - {type: Dynamic, host: 127.0.0.1, port: 1080, targetAddress: '', targetPort: 0}
                        - {type: Altro, host: 127.0.0.1, port: 1}
                  - {type: ssh, id: d, name: Quattro, group: g3, options: {host: quattro.test, user: ''}}
                  - {type: ssh, id: e, group: Vecchio nome, options: {host: cinque.test, auth: publicKey}}
                """, Optional.empty());
        assertEquals(List.of("Uno", "Due", "Tre", "Quattro", "[cinque.test]:2200"),
                result.hosts().stream().map(ImportedHost::name).toList());
        var one = result.hosts().get(0);
        assertEquals("predefinito", one.user());
        assertEquals(2200, one.port());
        assertEquals("Tabby", one.group());
        assertTrue(one.reuse());
        var two = result.hosts().get(1);
        assertEquals("del-gruppo", two.user());
        assertEquals("Lavoro / Server", two.group());
        var three = result.hosts().get(2);
        assertEquals("anna", three.user());
        assertEquals(22, three.port());
        assertEquals(AuthMethod.KEY, three.auth());
        assertEquals("/chiavi/anna@tre.test", three.keyFile());
        assertEquals("a", three.jumpKey());
        assertFalse(three.reuse());
        assertEquals(List.of("Locale 127.0.0.1:8080 → db.test:5432", "Remota 0.0.0.0:9000 → 127.0.0.1:80",
                "SOCKS 127.0.0.1:1080"), three.forwards().stream().map(PortForward::label).toList());
        assertEquals(6, three.notes().size(), three.notes().toString());
        assertEquals("io", result.hosts().get(3).user());
        assertTrue(result.hosts().get(3).group().contains("Giro"), "groups in a loop must not block");
        assertEquals("Vecchio nome", result.hosts().get(4).group());
        assertEquals(AuthMethod.AUTO, result.hosts().get(4).auth());
        assertEquals(List.of("Profili non SSH ignorati: 1"), result.warnings());
    }

    @Test
    void importsTheColorsOfEachHost() throws Exception {
        var sixteen = "['#000000', '#AA0000'" + ", '#00aa00'".repeat(14) + "]";
        var scheme = "{name: %s, foreground: '#E0DEF4', background: '#232136', cursor: '#59546d', colors: "
                + sixteen + "}";
        var result = read("""
                profileDefaults: {ssh: {terminalColorScheme: %s}}
                groups:
                  - {id: g, name: Gruppo, defaults: {ssh: {terminalColorScheme: %s}}}
                profiles:
                  - {type: ssh, name: suo, group: g, terminalColorScheme: %s, options: {host: a.test}}
                  - {type: ssh, name: gruppo, group: g, options: {host: a.test}}
                  - {type: ssh, name: tutti, options: {host: a.test}}
                  - {type: ssh, name: nessuno, group: g, terminalColorScheme: null, options: {host: a.test}}
                  - {type: ssh, name: senza nome, terminalColorScheme: %s, options: {host: a.test}}
                  - {type: ssh, name: sbagliato, terminalColorScheme: {name: x, colors: [rosso]}, options: {host: a.test}}
                """.formatted(scheme.formatted("Tutti"), scheme.formatted("Del gruppo"),
                scheme.formatted("Rose Pine Moon"), scheme.formatted("''")), Optional.empty());
        assertEquals(List.of("Rose Pine Moon", "Del gruppo", "Tutti", "-", "Schema di Tabby", "-"),
                result.hosts().stream().map(host -> host.colors().map(colors -> colors.name()).orElse("-")).toList());
        var own = result.hosts().getFirst().colors().orElseThrow();
        assertEquals("#e0def4", own.foreground());
        assertEquals("#232136", own.background());
        assertEquals("#59546d", own.cursor());
        assertEquals("#aa0000", own.colors().get(1));
        assertEquals(List.of(), result.hosts().get(3).notes());
        assertEquals(List.of("Lo schema colori non è valido: si usa quello delle impostazioni"),
                result.hosts().get(5).notes());

        var store = ProfileStore.open(directory.resolve("colors.json"));
        new HostImporter(store, TestVaults.at(directory.resolve("colors-vault.json")))
                .save(result.hosts(), result.hosts(), false);
        assertEquals(own, store.hosts().stream().filter(host -> host.name().equals("suo")).findFirst()
                .orElseThrow().colors());
    }

    @Test
    void leavesOutHostsThatWouldConnectInAnotherWay() throws Exception {
        var result = read("""
                ssh: {connections: [{name: vecchia}]}
                profiles:
                  - {type: ssh, id: ok, name: ok, options: {host: ok.test, proxyCommand: null, socksProxyHost: ''}}
                  - {type: ssh, name: comando, options: {host: a.test, proxyCommand: 'nc %h %p'}}
                  - {type: ssh, name: socks, options: {host: a.test, socksProxyHost: proxy.test}}
                  - {type: ssh, id: http, name: http, options: {host: a.test, httpProxyHost: proxy.test}}
                  - {type: ssh, name: dietro-proxy, options: {host: a.test, jumpHost: http}}
                  - {type: ssh, name: senza-jump, options: {host: a.test, jumpHost: manca}}
                  - {type: ssh, id: s, name: se-stesso, options: {host: a.test, jumpHost: s}}
                  - {type: ssh, id: g1, name: giro1, options: {host: a.test, jumpHost: g2}}
                  - {type: ssh, id: g2, name: giro2, options: {host: a.test, jumpHost: g1}}
                  - {type: ssh, name: variabile, options: {host: a.test, user: $USER}}
                  - {type: ssh, name: porta, options: {host: a.test, port: 99999}}
                  - {type: ssh, name: opzione, options: {host: -oProxyCommand=x}}
                  - {type: ssh, name: vuoto}
                """, Optional.empty());
        assertEquals(List.of("ok"), result.hosts().stream().map(ImportedHost::name).toList());
        for (var name : List.of("comando", "socks", "http", "dietro-proxy", "senza-jump", "se-stesso", "giro1",
                "giro2", "variabile", "porta", "opzione", "vuoto")) {
            assertTrue(result.warnings().stream().anyMatch(text -> text.startsWith(name + " non")), name);
        }
        assertTrue(result.warnings().stream().anyMatch(text -> text.contains("vecchia versione")));
    }

    // --- Vault ---

    @Test
    void readsPasswordsFromAVaultMadeByOtherPrograms() throws Exception {
        var yaml = "vault: " + resource("tabby-vault.json") + """

                profiles:
                  - {type: ssh, name: web, options: {host: web.test, port: 2222, user: anna}}
                  - {type: ssh, name: comune1, options: {host: x.test, user: comune, auth: password}}
                  - {type: ssh, name: comune2, options: {host: y.test, user: comune}}
                  - {type: ssh, name: propria, options: {host: z.test, user: anna, password: SEGRETO-propria}}
                  - {type: ssh, name: chiave, options: {host: x.test, user: comune, privateKeys: [/chiave]}}
                  - {type: ssh, name: agent, options: {host: x.test, user: comune, auth: agent}}
                  - {type: ssh, name: nessuna, options: {host: web.test, user: altro}}
                """;
        var result = read(yaml, Optional.of(PASSPHRASE));
        assertEquals(List.of("SEGRETO-web-é", "SEGRETO-comune", "SEGRETO-comune", "SEGRETO-propria", "", "", ""),
                result.hosts().stream().map(host -> host.password().map(secret -> secret.reveal()).orElse(""))
                        .toList());
        assertTrue(result.hosts().get(4).notes().getFirst().contains("non viene importata"));
        assertFalse(result.toString().contains("SEGRETO"), "a password must not appear in texts");

        var without = read(yaml, Optional.empty());
        assertTrue(without.hosts().getFirst().password().isEmpty());
        assertEquals(7, without.hosts().size());
        assertThrows(IOException.class, () -> read(yaml, Optional.of("sbagliata")));
    }

    @Test
    void readsEncryptedConfigurationsOnlyWithThePassphrase() throws Exception {
        var file = Files.writeString(directory.resolve("config.yaml"), resource("tabby-encrypted.json"));
        var config = TabbyConfig.load(file);
        assertTrue(config.isEncrypted() && config.hasVault());
        assertThrows(IOException.class, () -> config.read(Optional.empty(), "io"));
        assertThrows(IOException.class, () -> config.read(Optional.of("sbagliata"), "io"));
        var host = config.read(Optional.of(PASSPHRASE), "io").hosts().getFirst();
        assertEquals("Cifrato", host.name());
        assertEquals("SEGRETO-web-é", host.password().orElseThrow().reveal());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"version\": 1|\"version\": 2", "\"keySalt\": \"00|\"keySalt\": \"zz", "\"iv\": \"0001|\"iv\": \"",
            "\"contents\": \"|\"contents\": \"!", "\"contents\"|\"other\""})
    void refusesDamagedVaults(String change) throws Exception {
        var parts = change.split("\\|");
        var vault = resource("tabby-vault.json");
        var damaged = vault.replace(parts[0], parts[1]);
        assertNotEquals(vault, damaged);
        assertThrows(IOException.class, () -> read("vault: " + damaged + "\nprofiles: []\n", Optional.of(PASSPHRASE)));
    }

    // --- Files that are not trusted ---

    @Test
    void refusesHostileFilesWithoutQuotingThem() throws Exception {
        var expanding = new StringBuilder("a0: &a0 [x, x]\n");
        for (int i = 1; i < 60; i++) {
            expanding.append("a%d: &a%d [*a%d, *a%d]\n".formatted(i, i, i - 1, i - 1));
        }
        for (var text : List.of("", "testo", "[1, 2]", "profiles: [", "password: 'SEGRETO\n", "a: b: SEGRETO",
                "x: !!javax.script.ScriptEngineManager [SEGRETO]", expanding.toString(),
                "&a {*a : SEGRETO}", "[".repeat(100_000))) {
            var error = assertThrows(IOException.class, () -> read(text, Optional.empty()).hosts());
            var trace = new StringWriter();
            error.printStackTrace(new PrintWriter(trace));
            assertFalse(trace.toString().contains("SEGRETO"), "the error quotes the file");
        }
        var huge = directory.resolve("enorme.yaml");
        Files.write(huge, new byte[10 * 1024 * 1024 + 1]);
        assertThrows(IOException.class, () -> TabbyConfig.load(huge));
    }

    @Test
    void acceptsMissingAndUnexpectedValues() throws Exception {
        for (var text : List.of("{}", "a: 1", "profiles: null", "profiles: testo", "profiles: [1, null, [], {}]",
                "profiles: [{type: ssh, options: 3}]", "groups: [1, {id: [x]}]\nprofiles: [{type: ssh, group: [a]}]",
                "vault: 3\nprofiles: []", "encrypted: forse\nprofiles: []", "profiles: [{type: ssh, name: {a: b}}]")) {
            assertTrue(read(text, Optional.empty()).hosts().isEmpty(), text);
        }
    }

    // --- Saving ---

    @Test
    void savesJumpHostsAndKeepsPasswordsOnlyInTheVault() throws Exception {
        var found = read("vault: " + resource("tabby-vault.json") + """

                profiles:
                  - {type: ssh, id: j, name: bastion, options: {host: bastion.test, user: admin}}
                  - {type: ssh, name: uno, options: {host: x.test, user: comune, jumpHost: j}}
                  - {type: ssh, name: due, options: {host: y.test, user: comune, jumpHost: j}}
                  - {type: ssh, name: altro, options: {host: z.test}}
                """, Optional.of(PASSPHRASE)).hosts();
        var profiles = directory.resolve("profiles.json");
        var vault = TestVaults.at(directory.resolve("vault.json"));
        vault.create(MASTER);
        var store = ProfileStore.open(profiles);
        var importer = new HostImporter(store, vault);
        var summary = importer.save(found.subList(1, 3), found, true);
        assertEquals(new HostImporter.Summary(2, 1, 1), summary);
        assertEquals(3, store.hosts().size());
        var bastion = store.hosts().stream().filter(host -> host.name().equals("bastion")).findFirst().orElseThrow();
        var credential = (PasswordCredential) vault.credentials().orElseThrow().getFirst();
        assertEquals("SEGRETO-comune", credential.password().reveal());
        for (var host : store.hosts()) {
            if (!host.equals(bastion)) {
                assertEquals(bastion.id(), host.jump());
                assertEquals(credential.id(), host.credential());
            }
        }
        for (var file : List.of(profiles, directory.resolve("vault.json"))) {
            assertFalse(Files.readString(file).contains("SEGRETO"), file.toString());
        }
        assertEquals(store.hosts(), ProfileStore.open(profiles).hosts());
        assertTrue(importer.isSaved(found.get(1)));
        assertFalse(importer.isSaved(found.get(3)));

        // A jump host that is already saved is used again. Without passwords, the vault is not needed.
        vault.lock();
        assertEquals(new HostImporter.Summary(1, 0, 0), importer.save(found.subList(1, 2), found, false));
        assertEquals(4, store.hosts().size());
        assertEquals(2, store.hosts().stream().filter(host -> host.credential() == null).count());
        assertThrows(IOException.class, () -> importer.save(found.subList(2, 3), found, true));
        assertEquals(4, store.hosts().size(), "a locked vault must stop the whole import");
    }

    @Test
    void aFailedImportLeavesNothingBehind() throws Exception {
        var found = read("profiles: [{type: ssh, name: uno, options: {host: x.test, password: SEGRETO}}]",
                Optional.empty()).hosts();
        var config = Files.createDirectory(directory.resolve("config"));
        var vault = TestVaults.at(directory.resolve("vault.json"));
        vault.create(MASTER);
        var store = ProfileStore.open(config.resolve("profiles.json"));
        Files.setPosixFilePermissions(config, PosixFilePermissions.fromString("r-x------"));
        try {
            assertThrows(IOException.class, () -> new HostImporter(store, vault).save(found, found, true));
        } finally {
            Files.setPosixFilePermissions(config, PosixFilePermissions.fromString("rwx------"));
        }
        assertTrue(store.hosts().isEmpty());
        assertTrue(vault.credentials().orElseThrow().isEmpty(), "a credential was left without its host");
        assertEquals(1, new HostImporter(store, vault).save(found, found, false).hosts());
        assertNull(store.hosts().getFirst().credential());
    }

    private ImportResult read(String yaml, Optional<String> passphrase) throws IOException {
        var file = Files.writeString(directory.resolve("config.yaml"), yaml);
        return TabbyConfig.load(file).read(passphrase, "io");
    }

    private static String resource(String name) throws IOException {
        try (var input = TabbyConfigTest.class.getResourceAsStream(name)) {
            return new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }
}
