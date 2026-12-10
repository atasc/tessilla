package app.tessilla.plugin;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static app.tessilla.i18n.Texts.tr;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ClassVersionsTest {

    @TempDir
    Path folder;

    @Test
    void acceptsTheClassesOfThisJavaAndOfEarlierOnes() throws IOException {
        write("a/Old.class", 0, 52);
        write("a/Same.class", 0, 65);
        assertEquals(Optional.empty(), new ClassVersions(21).check(folder));
    }

    @Test
    void refusesTheClassesOfALaterJava() throws IOException {
        write("a/New.class", 0, 66);
        assertEquals(Optional.of(tr("plugins.newerJava", "a/New.class", 22, 21)), new ClassVersions(21).check(folder));
    }

    @Test
    void refusesTheClassesThatUsePreviewFeatures() throws IOException {
        write("a/Preview.class", 0xFFFF, 65);
        assertEquals(Optional.of(tr("plugins.previewClasses", "a/Preview.class")), new ClassVersions(21).check(folder));
    }

    @Test
    void ignoresTheClassesForLaterJavasOfAMultiReleaseJar() throws IOException {
        write("META-INF/versions/22/a/New.class", 0, 66);
        write("META-INF/versions/21/a/Same.class", 0, 65);
        assertEquals(Optional.empty(), new ClassVersions(21).check(folder));
        write("META-INF/versions/21/a/Wrong.class", 0, 66);
        assertEquals(Optional.of(tr("plugins.newerJava", "META-INF/versions/21/a/Wrong.class", 22, 21)),
                new ClassVersions(21).check(folder));
    }

    @Test
    void refusesAFileThatIsNotAClass() throws IOException {
        var file = folder.resolve("a/Fake.class");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "not a class");
        assertThrows(IOException.class, () -> new ClassVersions(21).check(folder));
    }

    private void write(String name, int minor, int major) throws IOException {
        var file = folder.resolve(name);
        Files.createDirectories(file.getParent());
        Files.write(file, ByteBuffer.allocate(8).putInt(0xCAFEBABE).putShort((short) minor)
                .putShort((short) major).array());
    }
}
