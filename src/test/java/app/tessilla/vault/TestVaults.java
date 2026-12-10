package app.tessilla.vault;

import java.nio.file.Path;

/** Creates vaults with the lowest allowed cost, to keep the tests fast. */
public final class TestVaults {

    private TestVaults() {
    }

    public static Vault at(Path file) {
        return new Vault(file, new KdfParameters(19 * 1024, 2, 1));
    }
}
