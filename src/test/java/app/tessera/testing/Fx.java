package app.tessera.testing;

import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.image.WritableImage;
import javafx.scene.input.Clipboard;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Helpers for tests that need a running JavaFX toolkit. */
public final class Fx {

    private static boolean started;

    private Fx() {
    }

    public static synchronized void start() throws Exception {
        if (started) {
            return;
        }
        var ready = new CountDownLatch(1);
        Platform.startup(ready::countDown);
        if (!ready.await(10, TimeUnit.SECONDS)) {
            throw new IllegalStateException("JavaFX did not start");
        }
        Platform.setImplicitExit(false);
        isolateClipboard();
        started = true;
    }

    /** Makes every test use a clipboard of its own: the one of the desktop belongs to the user. */
    private static void isolateClipboard() throws Exception {
        call(() -> {
            var local = Clipboard.class.getDeclaredMethod("getLocalClipboardImpl");
            local.setAccessible(true);
            var system = Clipboard.class.getDeclaredField("systemClipboard");
            system.setAccessible(true);
            system.set(null, local.invoke(null));
            if (Clipboard.getSystemClipboard() != local.invoke(null)) {
                throw new IllegalStateException("The tests would use the real clipboard");
            }
            return null;
        });
    }

    public static <T> T call(Callable<T> action) throws Exception {
        var result = new CompletableFuture<T>();
        Platform.runLater(() -> {
            try {
                result.complete(action.call());
            } catch (Throwable e) {
                result.completeExceptionally(e);
            }
        });
        return result.get(10, TimeUnit.SECONDS);
    }

    public static boolean waitUntil(BooleanSupplier condition, long timeoutMillis) throws InterruptedException {
        var deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                return false;
            }
            Thread.sleep(25);
        }
        return true;
    }

    /** Counts pixels that differ from the top-right background pixel. */
    public static int drawnPixels(WritableImage image) {
        var reader = image.getPixelReader();
        int width = (int) image.getWidth();
        int height = (int) image.getHeight();
        int background = reader.getArgb(width - 1, 0);
        int count = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if (reader.getArgb(x, y) != background) {
                    count++;
                }
            }
        }
        return count;
    }

    public static WritableImage snapshot(Node node) throws Exception {
        return call(() -> node.snapshot(null, null));
    }

    public static void save(WritableImage image, String name) throws Exception {
        int width = (int) image.getWidth();
        int height = (int) image.getHeight();
        var copy = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                copy.setRGB(x, y, image.getPixelReader().getArgb(x, y));
            }
        }
        var directory = Files.createDirectories(Path.of(System.getProperty("tessera.snapshots")));
        ImageIO.write(copy, "png", directory.resolve(name + ".png").toFile());
    }
}
