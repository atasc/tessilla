package app.tessilla;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Modifier;

import static org.junit.jupiter.api.Assertions.assertTrue;

class TessillaAppTest {

    /** Otherwise the Java launcher skips it, and with it the language of the settings. */
    @Test
    void mainIsPublicAndStatic() throws NoSuchMethodException {
        var main = TessillaApp.class.getDeclaredMethod("main", String[].class);
        assertTrue(Modifier.isPublic(main.getModifiers()), "main must be public");
        assertTrue(Modifier.isStatic(main.getModifiers()), "main must be static");
    }
}
