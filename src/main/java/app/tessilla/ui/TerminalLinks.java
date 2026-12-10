package app.tessilla.ui;

import io.github.vlaaad.ghosttyfx.TerminalLink;
import io.github.vlaaad.ghosttyfx.TerminalView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;
import java.util.Optional;

/**
 * Finds the link at a point of a terminal, also when the program uses the mouse. GhosttyFX then stops
 * looking for links, and the method that finds them is private: it is called anyway. If a later version
 * of GhosttyFX changes it, links are only found as GhosttyFX itself does. Use on the JavaFX thread only.
 */
final class TerminalLinks {

    private static final Logger LOG = LoggerFactory.getLogger(TerminalLinks.class);
    private static final Methods METHODS = Methods.find();

    private record Methods(Method hit, Method link, Method target) {

        private static Methods find() {
            try {
                var hit = TerminalView.class.getDeclaredMethod("contentHit", double.class, double.class);
                var link = TerminalView.class.getDeclaredMethod("activeLink", hit.getReturnType());
                var target = link.getReturnType().getDeclaredMethod("terminalLink");
                hit.setAccessible(true);
                link.setAccessible(true);
                target.setAccessible(true);
                return new Methods(hit, link, target);
            } catch (ReflectiveOperationException | RuntimeException e) {
                LOG.warn("Links cannot be found in programs that use the mouse", e);
                return null;
            }
        }
    }

    private TerminalLinks() {
    }

    /** Whether links can be found in programs that use the mouse. For the tests. */
    static boolean available() {
        return METHODS != null;
    }

    /** @param x and {@code y} are in the coordinates of the view */
    static Optional<TerminalLink> at(TerminalView view, double x, double y) {
        if (METHODS == null) {
            return Optional.ofNullable(view.getHoveredLink());
        }
        try {
            var hit = METHODS.hit().invoke(view, x, y);
            var link = hit == null ? null : METHODS.link().invoke(view, hit);
            return Optional.ofNullable(link == null ? null : (TerminalLink) METHODS.target().invoke(link));
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOG.debug("Could not find a link", e);
            return Optional.empty();
        }
    }

    /** The address that a link opens. */
    static String address(TerminalLink link) {
        return switch (link) {
            case TerminalLink.Osc8(var target) -> target;
            case TerminalLink.Regex(_, var match) -> match.group();
        };
    }
}
