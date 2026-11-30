package app.tessera.ssh;

import app.tessera.ssh.KnownHosts.Verdict;
import app.tessera.testing.TestServer;
import org.apache.sshd.common.config.keys.PublicKeyEntry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.PublicKey;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KnownHostsTest {

    private static PublicKey first;
    private static PublicKey second;
    private static PublicKey rsa;

    @TempDir
    Path directory;

    @BeforeAll
    static void createKeys() throws Exception {
        first = TestServer.ecKey().getPublic();
        second = TestServer.ecKey().getPublic();
        rsa = TestServer.rsaKey().getPublic();
    }

    @Test
    void remembersHostsByPortAndBlocksOtherKeys() throws Exception {
        var hosts = new KnownHosts(directory.resolve("new/known_hosts"), List.of());
        assertEquals(Verdict.UNKNOWN, hosts.check(host("example.org", 22), first));
        hosts.add(host("example.org", 22), first);
        hosts.add(host("Example.org", 22), first);
        hosts.add(host("example.org", 2222), second);

        assertEquals(Verdict.TRUSTED, hosts.check(host("EXAMPLE.org", 22), first));
        assertEquals(Verdict.CHANGED, hosts.check(host("example.org", 22), second));
        assertEquals(Verdict.CHANGED, hosts.check(host("example.org", 22), rsa), "a new key type is a change too");
        assertEquals(Verdict.TRUSTED, hosts.check(host("example.org", 2222), second));
        assertEquals(Verdict.CHANGED, hosts.check(host("example.org", 2222), first));
        assertEquals(Verdict.UNKNOWN, hosts.check(host("example.org", 2022), first));
        assertEquals(Verdict.UNKNOWN, hosts.check(host("example.com", 22), first));
        assertEquals(Set.of("ecdsa-sha2-nistp256"), hosts.keyTypes(host("example.org", 22)));
        assertThrows(IOException.class, () -> hosts.add(host("example.org", 22), second));
        assertEquals(2, Files.readAllLines(hosts.userFile()).size());
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(hosts.userFile())));
        assertEquals("rwx------",
                PosixFilePermissions.toString(Files.getPosixFilePermissions(hosts.userFile().getParent())));
    }

    @Test
    void readsRevokedPatternsIpv6AndDamagedFiles() throws Exception {
        var file = directory.resolve("known_hosts");
        var global = directory.resolve("global");
        Files.write(file, ("# comment è\nbroken line\nhost.test ssh-ed25519 notbase64\n"
                + "@revoked * " + text(second) + "\n"
                + "@cert-authority *.corp.test " + text(rsa) + "\n"
                + "*.lan.test,!bad.lan.test " + text(first)).getBytes(StandardCharsets.ISO_8859_1));
        Files.writeString(global, "global.test " + text(first) + "\n");
        var hosts = new KnownHosts(file, List.of(global, directory.resolve("missing")));

        assertEquals(Verdict.REVOKED, hosts.check(host("any.test", 22), second));
        assertEquals(Verdict.TRUSTED, hosts.check(host("a.lan.test", 22), first));
        assertEquals(Verdict.UNKNOWN, hosts.check(host("bad.lan.test", 22), first));
        assertEquals(Verdict.UNKNOWN, hosts.check(host("x.corp.test", 22), rsa));
        assertEquals(Verdict.TRUSTED, hosts.check(host("global.test", 22), first));
        assertEquals(Verdict.CHANGED, hosts.check(host("global.test", 22), rsa));

        hosts.add(host("::1", 2222), first);
        assertEquals(Verdict.TRUSTED, hosts.check(host("::1", 2222), first));
        assertEquals(Verdict.TRUSTED, hosts.check(host("a.lan.test", 22), first), "the last line was kept whole");
    }

    /** OpenSSH must understand our file, and we must understand its hashed names. */
    @Test
    void isCompatibleWithOpenSsh() throws Exception {
        var file = directory.resolve("known_hosts");
        var hosts = new KnownHosts(file, List.of());
        hosts.add(host("example.org", 22), first);
        hosts.add(host("example.org", 2222), second);
        assertEquals(0, keygen("-F", "[example.org]:2222", "-f", file.toString()));
        assertEquals(0, keygen("-H", "-f", file.toString()));

        assertTrue(Files.readString(file).startsWith("|1|"));
        assertEquals(Verdict.TRUSTED, hosts.check(host("example.org", 22), first));
        assertEquals(Verdict.CHANGED, hosts.check(host("example.org", 22), second));
        assertEquals(Verdict.TRUSTED, hosts.check(host("example.org", 2222), second));
        assertEquals(Verdict.CHANGED, hosts.check(host("example.org", 2222), first));
        assertEquals(Verdict.UNKNOWN, hosts.check(host("other.org", 22), first));
    }

    @Test
    void parsesAddresses() {
        assertEquals(host("server.test", 2222, "anna"), SshHost.parse(" anna@Server.test:2222 ", "me"));
        assertEquals(host("server.test", 22, "me"), SshHost.parse("server.test", "me"));
        assertEquals(host("fe80::1", 22, "anna"), SshHost.parse("anna@[fe80::1]", "me"));
        assertEquals("anna@[fe80::1]:2222", SshHost.parse("anna@[fe80::1]:2222", "me").label());
        for (var wrong : List.of("", "a b", "host:0", "host:70000", "-oProxyCommand=x", "x@-host", "a@b@c", "host:")) {
            assertThrows(IllegalArgumentException.class, () -> SshHost.parse(wrong, "me"), wrong);
        }
    }

    private static int keygen(String... arguments) throws Exception {
        var command = new java.util.ArrayList<>(List.of("ssh-keygen"));
        command.addAll(List.of(arguments));
        var process = new ProcessBuilder(command).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        assertTrue(process.waitFor(10, TimeUnit.SECONDS));
        return process.exitValue();
    }

    private static String text(PublicKey key) {
        return PublicKeyEntry.toString(key);
    }

    private static SshHost host(String name, int port) {
        return host(name, port, "me");
    }

    private static SshHost host(String name, int port, String user) {
        return new SshHost(name, port, user, AuthMethod.AUTO, Optional.empty());
    }
}
