package app.tessilla.s3;

import app.tessilla.plugin.api.FileItem;
import app.tessilla.s3.Acl.Permission;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Who can use buckets, files and the files of folders.
 */
class S3AccessTest {

  private FakeS3 s3;
  private S3Client client;
  private S3Access access;

  @BeforeEach
  void start() throws IOException {
    s3 = new FakeS3();
    s3.bucket("dati");
    s3.put("dati", "leggimi.txt", "ciao");
    s3.put("dati", "foto/mare.jpg", "onde");
    s3.put("dati", "foto/2024/monti.jpg", "neve");
    s3.put("dati", "altro.txt", "no");
    client = new S3Client(s3.endpoint(), true, new Credentials(FakeS3.ACCESS_KEY, FakeS3.SECRET_KEY, ""),
        FakeS3.REGION, new ConcurrentHashMap<>(), Clock.systemUTC());
    access = new S3Access(client);
  }

  @AfterEach
  void stop() {
    client.close();
    s3.close();
  }

  @Test
  void readsWhatEachCanDo() throws IOException {
    var shown = access.read(file("/dati/leggimi.txt"));
    assertTrue(shown.usesAcls());
    assertEquals(FakeS3.OWNER_ID, shown.acl().owner().id());
    assertEquals("anna", shown.acl().owner().name());
    assertEquals(Set.of(Permission.FULL_CONTROL), shown.acl().of(shown.acl().owner()));
    assertFalse(shown.acl().isPublic());
  }

  @Test
  void makesAFilePublicAndPrivateAgain() throws IOException {
    var owner = access.read(file("/dati/leggimi.txt")).acl().owner();
    var open = new Acl(owner, Map.of(owner, Set.of(Permission.FULL_CONTROL), Acl.ALL_USERS, Set.of(Permission.READ)));
    assertEquals(1, access.apply(List.of(file("/dati/leggimi.txt")), open, false, _ -> {
    }, () -> false));
    var read = client.acl("dati", "leggimi.txt");
    assertTrue(read.isPublic());
    assertEquals(Set.of(Permission.FULL_CONTROL), read.of(owner));
    assertFalse(client.acl("dati", "altro.txt").isPublic());

    access.apply(List.of(file("/dati/leggimi.txt")), Acl.privateTo(owner), false, _ -> {
    }, () -> false);
    assertFalse(client.acl("dati", "leggimi.txt").isPublic());
  }

  @Test
  void aFolderChangesAllItsFiles() throws IOException {
    var owner = access.read(folder("/dati/foto")).acl().owner();
    var open = new Acl(owner, Map.of(owner, Set.of(Permission.FULL_CONTROL), Acl.ALL_USERS,
        Set.of(Permission.READ, Permission.WRITE)));
    var progress = new ArrayList<Integer>();
    assertEquals(2, access.apply(List.of(folder("/dati/foto")), open, false, progress::add, () -> false));
    assertEquals(List.of(1, 2), progress);
    assertTrue(client.acl("dati", "foto/mare.jpg").isPublic());
    assertTrue(client.acl("dati", "foto/2024/monti.jpg").isPublic());
    // Writing is only for buckets.
    assertEquals(Set.of(Permission.READ), client.acl("dati", "foto/mare.jpg").of(Acl.ALL_USERS));
    assertFalse(client.acl("dati", "leggimi.txt").isPublic());
    assertTrue(access.read(folder("/dati/foto")).acl().isPublic());
  }

  @Test
  void aBucketAndOptionallyItsFiles() throws IOException {
    var owner = access.read(folder("/dati")).acl().owner();
    var listing = new Acl(owner, Map.of(owner, Set.of(Permission.FULL_CONTROL),
        Acl.AUTHENTICATED_USERS, Set.of(Permission.READ, Permission.WRITE)));
    assertEquals(1, access.apply(List.of(folder("/dati")), listing, false, _ -> {
    }, () -> false));
    assertEquals(Set.of(Permission.READ, Permission.WRITE), client.acl("dati", "").of(Acl.AUTHENTICATED_USERS));
    assertTrue(client.acl("dati", "leggimi.txt").of(Acl.AUTHENTICATED_USERS).isEmpty());

    assertEquals(5, access.apply(List.of(folder("/dati")), listing, true, _ -> {
    }, () -> false));
    assertEquals(Set.of(Permission.READ), client.acl("dati", "foto/2024/monti.jpg").of(Acl.AUTHENTICATED_USERS));
  }

  @Test
  void stopsWhenAsked() throws IOException {
    var owner = access.read(folder("/dati/foto")).acl().owner();
    var open = new Acl(owner, Map.of(owner, Set.of(Permission.FULL_CONTROL), Acl.ALL_USERS, Set.of(Permission.READ)));
    var count = new int[1];
    assertThrows(InterruptedIOException.class, () -> access.apply(List.of(folder("/dati/foto")), open, false,
        done -> count[0] = done, () -> count[0] >= 1));
    assertEquals(1, s3.acls.size());
  }

  @Test
  void bucketsWithoutListsSayItBeforeAnyChange() throws IOException {
    s3.aclsOff.add("dati");
    var shown = access.read(file("/dati/leggimi.txt"));
    assertFalse(shown.usesAcls());
    var owner = shown.acl().owner();
    var problem = assertThrows(S3Exception.class, () -> access.apply(List.of(file("/dati/leggimi.txt")),
        Acl.privateTo(owner), false, _ -> {
        }, () -> false));
    assertTrue(problem.getMessage().contains("policy"), problem.getMessage());
  }

  @Test
  void publicAccessCanBeBlocked() throws IOException {
    s3.blockPublic.add("dati");
    var owner = access.read(file("/dati/leggimi.txt")).acl().owner();
    var open = new Acl(owner, Map.of(owner, Set.of(Permission.FULL_CONTROL), Acl.ALL_USERS, Set.of(Permission.READ)));
    assertThrows(S3Exception.class, () -> access.apply(List.of(file("/dati/leggimi.txt")), open, false, _ -> {
    }, () -> false));
    assertFalse(client.acl("dati", "leggimi.txt").isPublic());
  }

  @Test
  void anotherOwnerKeepsTheGrantsOfTheOwner() {
    var anna = Acl.Grantee.user("a", "anna");
    var bruno = Acl.Grantee.user("b", "bruno");
    var acl = new Acl(anna, Map.of(anna, Set.of(Permission.FULL_CONTROL), Acl.ALL_USERS, Set.of(Permission.READ)));
    var moved = acl.forOwner(bruno);
    assertEquals(bruno, moved.owner());
    assertEquals(Set.of(Permission.FULL_CONTROL), moved.of(bruno));
    assertTrue(moved.of(anna).isEmpty());
    assertTrue(moved.isPublic());
    assertTrue(moved.xml().contains("<Owner><ID>b</ID></Owner>"));
  }

  private static FileItem file(String path) {
    return new FileItem(path.substring(path.lastIndexOf('/') + 1), path, false, 1, Instant.EPOCH);
  }

  private static FileItem folder(String path) {
    return new FileItem(path.substring(path.lastIndexOf('/') + 1), path, true, 0, Instant.EPOCH);
  }
}
