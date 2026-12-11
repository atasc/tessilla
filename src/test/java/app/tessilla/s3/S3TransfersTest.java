package app.tessilla.s3;

import app.tessilla.files.FileSource;
import app.tessilla.files.PartialFiles;
import app.tessilla.files.RemoteText;
import app.tessilla.files.Transfer;
import app.tessilla.files.Transfer.Conflict;
import app.tessilla.files.Transfer.State;
import app.tessilla.files.TransferQueue;
import app.tessilla.plugin.StoreSessions;
import app.tessilla.terminal.TerminalSession;
import app.tessilla.testing.Fx;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The files of S3 through the transfers and the editors of Tessilla, as a tab of the plugin uses them.
 */
@Timeout(60)
class S3TransfersTest {

  @TempDir
  Path directory;

  private FakeS3 s3;
  private TerminalSession session;
  private FileSource source;
  private TransferQueue queue;
  private Path local;

  @BeforeEach
  void start() throws Exception {
    s3 = new FakeS3();
    s3.bucket("dati");
    var account = new Account("", "Prova", s3.endpoint(), FakeS3.REGION, "", FakeS3.ACCESS_KEY,
        FakeS3.SECRET_KEY, "dati", true);
    var factory = StoreSessions.of(new S3Store(account, AwsProfiles.ofUser()));
    assertTrue(factory.filesOnly());
    assertEquals("s3:" + account.id(), factory.key());
    session = factory.open(80, 24, null);
    source = session.files().orElseThrow();
    assertFalse(source.hasCommands());
    assertFalse(source.hasPermissions());
    queue = new TransferQueue(source, PartialFiles.inMemory(), 3);
    local = Files.createDirectory(directory.resolve("locale"));
  }

  @AfterEach
  void stop() {
    queue.close();
    session.close();
    s3.close();
  }

  private static Transfer.Progress await(Transfer transfer) throws InterruptedException {
    assertTrue(Fx.waitUntil(() -> transfer.progress().finished(), 40_000), "not finished");
    return transfer.progress();
  }

  @Test
  void uploadsAndDownloadsFolders() throws Exception {
    var tree = Files.createDirectories(local.resolve("albero/rami"));
    Files.writeString(tree.resolve("foglia.txt"), "verde");
    Files.writeString(local.resolve("albero/radice.txt"), "marrone");
    var big = new byte[S3Upload.SINGLE_LIMIT + 1000];
    new Random(3).nextBytes(big);
    Files.write(local.resolve("albero/grande.bin"), big);

    var upload = await(queue.upload(List.of(local.resolve("albero")), "/dati", Conflict.SKIP));
    assertEquals(State.DONE, upload.state(), upload.message());
    assertEquals(3, upload.files());
    assertEquals(Set.of("albero/", "albero/rami/", "albero/rami/foglia.txt", "albero/radice.txt",
        "albero/grande.bin"), s3.keys("dati"));
    assertArrayEquals(big, s3.get("dati", "albero/grande.bin").orElseThrow());

    Files.writeString(local.resolve("albero/radice.txt"), "cambiata");
    assertEquals(1, await(queue.upload(List.of(local.resolve("albero/radice.txt")), "/dati/albero",
        Conflict.SKIP)).skipped());
    assertEquals(State.DONE, await(queue.upload(List.of(local.resolve("albero/radice.txt")), "/dati/albero",
        Conflict.REPLACE)).state());
    assertEquals("cambiata", new String(s3.get("dati", "albero/radice.txt").orElseThrow(), UTF_8));

    var target = Files.createDirectory(directory.resolve("scaricati"));
    try (var remote = source.open()) {
      var folder = remote.find("/dati/albero").orElseThrow();
      var download = await(queue.download(List.of(folder), target, Conflict.SKIP));
      assertEquals(State.DONE, download.state(), download.message());
    }
    assertEquals("verde", Files.readString(target.resolve("albero/rami/foglia.txt")));
    assertEquals(-1, Files.mismatch(local.resolve("albero/grande.bin"), target.resolve("albero/grande.bin")));
    assertEquals(0, s3.openUploads());
  }

  @Test
  void cancellingLeavesNothing() throws Exception {
    var big = new byte[S3Upload.SINGLE_LIMIT * 4];
    Files.write(local.resolve("enorme.bin"), big);
    var transfer = queue.upload(List.of(local.resolve("enorme.bin")), "/dati", Conflict.SKIP);
    assertTrue(Fx.waitUntil(() -> transfer.progress().bytes() > S3Upload.MIN_PART, 20_000));
    queue.cancel(transfer);
    assertTrue(await(transfer).finished());
    assertTrue(Fx.waitUntil(() -> s3.openUploads() == 0, 10_000), "parts left");
    assertTrue(s3.get("dati", "enorme.bin").isEmpty());
  }

  @Test
  void editsTexts() throws IOException {
    s3.put("dati", "note.txt", "prima");
    try (var remote = source.open()) {
      assertEquals("/dati", remote.home());
      assertEquals("/dati/note.txt", remote.resolve("/dati/./altro/../note.txt"));
      var text = RemoteText.load(remote, remote.find("/dati/note.txt").orElseThrow());
      assertEquals("prima", text.text());
      assertTrue(text.save(remote, "dopo", false).isPresent());
      assertEquals("dopo", new String(s3.get("dati", "note.txt").orElseThrow(), UTF_8));
      // Changed by someone else in the meantime.
      s3.put("dati", "note.txt", "di altri");
      assertTrue(text.save(remote, "mio", false).isEmpty());

      remote.makeFile("/dati/vuoto.txt");
      assertEquals(0, s3.get("dati", "vuoto.txt").orElseThrow().length);
      assertThrows(IOException.class, () -> remote.makeFile("/dati/vuoto.txt"));
      assertEquals(List.of("vuoto.txt"), remote.findExisting("/dati", List.of("nuovo.txt", "vuoto.txt")));
      remote.rename(remote.find("/dati/vuoto.txt").orElseThrow(), "pieno.txt");
      assertEquals(Set.of("note.txt", "pieno.txt"), s3.keys("dati"));
    }
  }
}
