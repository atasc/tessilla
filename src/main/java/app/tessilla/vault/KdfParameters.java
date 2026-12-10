package app.tessilla.vault;

import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;

import java.text.Normalizer;
import java.util.Arrays;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Cost of turning the master password into a key with Argon2id. The limits reject weak values, and
 * values that would exhaust the memory when reading a damaged or hostile file. The memory limit
 * must fit in the heap of the application, see {@code maxHeap} in {@code gradle.properties}.
 */
record KdfParameters(int memoryKib, int iterations, int parallelism) {

    static final KdfParameters DEFAULT = new KdfParameters(256 * 1024, 3, 1);
    static final int KEY_BYTES = 32;

    private static final int MIN_MEMORY_KIB = 19 * 1024;
    private static final int MAX_MEMORY_KIB = 512 * 1024;

    KdfParameters {
        if (memoryKib < MIN_MEMORY_KIB || memoryKib > MAX_MEMORY_KIB
                || iterations < 2 || iterations > 10 || parallelism < 1 || parallelism > 4) {
            throw new IllegalArgumentException("Argon2id parameters out of range");
        }
    }

    byte[] deriveKey(String password, byte[] salt) {
        // The same characters can be typed in different forms, which must give the same key.
        var bytes = Normalizer.normalize(password, Normalizer.Form.NFC).getBytes(UTF_8);
        try {
            var generator = new Argon2BytesGenerator();
            generator.init(new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                    .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                    .withMemoryAsKB(memoryKib)
                    .withIterations(iterations)
                    .withParallelism(parallelism)
                    .withSalt(salt)
                    .build());
            var key = new byte[KEY_BYTES];
            generator.generateBytes(bytes, key);
            return key;
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }
}
