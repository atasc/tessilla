package app.tessilla.ssh;

import app.tessilla.ssh.KnownHosts.Verdict;
import app.tessilla.testing.TestServer;
import org.apache.sshd.common.config.keys.PublicKeyEntry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.PublicKey;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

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

  /**
   * OpenSSH must understand our file, and we must understand its hashed names.
   */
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

  /**
   * A difference could trust the wrong host, or ignore that a key was revoked.
   */
  @ParameterizedTest
  @ValueSource(strings = {
      "*", "example.org", "EXAMPLE.Org", "example.*", "ex?mple.org", "example?org", "example", "e*g",
      "example.org*",
      "[example.org]:2222", "[example.*]:2222", "[example.org]:*", "[*]:2222", "*:2222", "?example.org]:2222",
      "[example.org]:22", "example.org:2222", "[e-x]ample.org", "example.org,other.org", "other.org,example.org",
      "*,!example.org", "!example.org,*", "*,![example.org]:2222", "!other.org", "!*", "*,!other.*",
      ",example.org",
      "example\\.org", "(example|other).org", "**", ".*"})
  void comparesNamesAsOpenSshDoes(String names) throws Exception {
    var file = directory.resolve("known_hosts");
    for (int port : List.of(22, 2222)) {
      var host = host("example.org", port);
      Files.writeString(file, names + " " + text(first) + "\n");
      var hosts = new KnownHosts(file, List.of());
      boolean known = keygen("-F", host.address(), "-f", file.toString()) == 0;
      assertEquals(known ? Verdict.TRUSTED : Verdict.UNKNOWN, hosts.check(host, first), "port " + port);
      for (var space : List.of(" ", "\t", "  \t")) {
        Files.writeString(file, "@revoked" + space + names + space + text(first) + "\n");
        assertEquals(known ? Verdict.REVOKED : Verdict.UNKNOWN, hosts.check(host, first), "port " + port);
      }
    }
  }

  @Test
  void replacesOnlyTheKeysOfOneHostAndKeepsEveryOtherByte() throws Exception {
    // OpenSSH would still trust this key, which SSHD cannot read.
    var unsupported = "sk-ssh-ed25519@openssh.com " + Base64.getEncoder().encodeToString(
        ("\0\0\0\032sk-ssh-ed25519@openssh.com\0\0\0\040" + "k".repeat(32) + "\0\0\0\004ssh:")
            .getBytes(StandardCharsets.ISO_8859_1));
    var start = "# comment è\r\n\n  other.test " + text(first) + "  note è\r\nbroken line\n";
    var end = "web.test.other " + text(first) + "\n[web.test]:2222 " + text(first) + "\n"
        + "@revoked web.test " + text(TestServer.ecKey().getPublic()) + "\n"
        + "@cert-authority *.test " + text(rsa) + "\nlast.test " + text(rsa);
    var file = Files.write(directory.resolve("real"), (start
        + "WEB.test " + text(first) + "\n"
        + "web.test " + text(rsa) + " comment\n"
        + "web.test " + unsupported + "\n"
        + "\talias.test,web.test,192.0.2.1 " + text(first) + " shared\r\n"
        + end).getBytes(StandardCharsets.ISO_8859_1));
    var link = Files.createSymbolicLink(directory.resolve("known_hosts"), file);
    var before = Files.readAllBytes(file);
    var hosts = new KnownHosts(link, List.of(directory.resolve("missing")));
    var web = host("web.test", 22);
    assertEquals(Optional.empty(), hosts.replaceProblem(web));

    hosts.replace(web, hosts.keys(web), second);
    assertEquals(start + "\talias.test,192.0.2.1 " + text(first) + " shared\r\n" + end
            + "\nweb.test " + text(second) + "\n",
        new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1));
    assertTrue(Files.isSymbolicLink(link));
    assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
    assertArrayEquals(before, Files.readAllBytes(hosts.backupFile()));
    assertEquals(Verdict.TRUSTED, hosts.check(web, second));
    assertEquals(Verdict.CHANGED, hosts.check(web, first));
    assertEquals(Verdict.CHANGED, hosts.check(web, rsa));
    assertEquals(Verdict.TRUSTED, hosts.check(host("alias.test", 22), first));
    assertEquals(Verdict.TRUSTED, hosts.check(host("192.0.2.1", 22), first));
    assertEquals(Verdict.TRUSTED, hosts.check(host("web.test", 2222), first));

    // The same choice in another pane changes nothing, and keeps the useful backup.
    var after = Files.readAllBytes(file);
    hosts.replace(web, List.of(first, rsa), second);
    assertArrayEquals(after, Files.readAllBytes(file));
    assertArrayEquals(before, Files.readAllBytes(hosts.backupFile()));

    var port = host("web.test", 2222);
    hosts.replace(port, hosts.keys(port), rsa);
    assertEquals(Verdict.TRUSTED, hosts.check(port, rsa));
    assertEquals(Verdict.TRUSTED, hosts.check(web, second));
  }

  @Test
  void removesOnlyTheKeysOfOneHostLikeSshKeygen() throws Exception {
    var file = directory.resolve("known_hosts");
    var hosts = new KnownHosts(file, List.of());
    var web = host("web.test", 22);
    var other = host("web.test", 2222);
    hosts.add(web, first);
    hosts.add(other, first);
    Files.writeString(file, Files.readString(file) + "alias.test,web.test " + text(rsa) + " shared\n");
    var before = Files.readString(file);

    // The user saw other keys: someone changed the file meanwhile.
    assertThrows(IOException.class, () -> hosts.remove(web, List.of(second)));
    assertEquals(before, Files.readString(file));

    hosts.remove(web, hosts.keys(web));
    assertEquals(Verdict.UNKNOWN, hosts.check(web, first));
    assertEquals(Verdict.TRUSTED, hosts.check(other, first), "another port is another host");
    assertEquals(Verdict.TRUSTED, hosts.check(host("alias.test", 22), rsa));
    assertEquals(before, Files.readString(hosts.backupFile()));
    assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
    // From another pane, nothing is left to do.
    var after = Files.readString(file);
    hosts.remove(web, List.of(first, rsa));
    assertEquals(after, Files.readString(file));

    // Hashed names, as OpenSSH writes them, are removed too.
    hosts.add(web, second);
    assertEquals(0, keygen("-H", "-f", file.toString()));
    hosts.remove(web, List.of(second));
    assertEquals(Verdict.UNKNOWN, hosts.check(web, second));
    assertEquals(Verdict.TRUSTED, hosts.check(other, first));
  }

  @Test
  void writesTheCommandOfOpenSsh() {
    var standard = new KnownHosts(Path.of(System.getProperty("user.home"), ".ssh", "known_hosts"), List.of());
    assertEquals("ssh-keygen -R 10.85.10.205", standard.removeCommand(host("10.85.10.205", 22)));
    assertEquals("ssh-keygen -R '[web.test]:2222'", standard.removeCommand(host("web.test", 2222)));
    var own = new KnownHosts(directory.resolve("known_hosts"), List.of());
    assertEquals("ssh-keygen -R web.test -f '" + directory.resolve("known_hosts").toAbsolutePath() + "'",
        own.removeCommand(host("web.test", 22)));
  }

  @Test
  void replacesNamesHashedByOpenSsh() throws Exception {
    var file = directory.resolve("known_hosts");
    var hosts = new KnownHosts(file, List.of());
    for (var host : List.of(host("example.org", 22), host("example.org", 2222), host("::1", 2222))) {
      hosts.add(host, first);
    }
    assertEquals(0, keygen("-H", "-f", file.toString()));
    for (var host : List.of(host("example.org", 2222), host("::1", 2222))) {
      hosts.replace(host, hosts.keys(host), second);
      assertEquals(List.of(second), hosts.keys(host));
      assertEquals(0, keygen("-F", host.address(), "-f", file.toString()));
    }
    assertEquals(List.of(first), hosts.keys(host("example.org", 22)));
    assertEquals(3, Files.readAllLines(file).size());
    assertEquals(0, keygen("-l", "-f", file.toString()), "OpenSSH must be able to read the file");
  }

  @Test
  void neverReplacesWhenTheResultIsNotCertain() throws Exception {
    var file = directory.resolve("known_hosts");
    var global = directory.resolve("global");
    Files.writeString(global, "\nglobal.test " + text(first) + "\n");
    var contents = "*.lan.test " + text(first) + "\nexact.lan.test " + text(first) + "\n"
        + "a?.test,web.test " + text(first) + "\n!bad.test,ok.test " + text(first) + "\n"
        + "plain.test " + text(first) + "\nglobal.test " + text(first) + "\n@revoked * " + text(rsa) + "\n";
    Files.writeString(file, contents);
    var hosts = new KnownHosts(file, List.of(global));

    for (var name : List.of("a.lan.test", "exact.lan.test", "a1.test", "web.test", "ok.test")) {
      var host = host(name, 22);
      assertTrue(hosts.replaceProblem(host).orElseThrow().contains("altri host"), name);
      assertThrows(IOException.class, () -> hosts.replace(host, hosts.keys(host), second), name);
    }
    var inGlobal = host("global.test", 22);
    assertTrue(hosts.replaceProblem(inGlobal).orElseThrow().contains("riga 2 di " + global));
    assertThrows(IOException.class, () -> hosts.replace(inGlobal, hosts.keys(inGlobal), second));

    var plain = host("plain.test", 22);
    assertEquals(Optional.empty(), hosts.replaceProblem(plain));
    assertTrue(assertThrows(IOException.class, () -> hosts.replace(plain, List.of(first), rsa))
        .getMessage().contains("revocata"));
    for (var seen : List.of(List.of(second), List.of(first, second), List.<PublicKey>of())) {
      assertTrue(assertThrows(IOException.class, () -> hosts.replace(plain, seen, second))
          .getMessage().contains("nel frattempo"));
    }
    assertThrows(IOException.class, () -> hosts.replace(host("new.test", 22), List.of(first), second));
    assertEquals(contents, Files.readString(file));
    assertFalse(Files.exists(hosts.backupFile()));

    // Without a backup nothing may change.
    Files.createDirectories(hosts.backupFile().resolve("not empty"));
    assertThrows(IOException.class, () -> hosts.replace(plain, List.of(first), second));
    assertEquals(contents, Files.readString(file));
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
