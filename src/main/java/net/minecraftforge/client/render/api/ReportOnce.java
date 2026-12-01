package net.minecraftforge.client.render.api;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * "Say this once", per kind of request.
 *
 * <p><b>Why it is its own class.</b> The rule it enforces - one line per kind, however many times a frame calls it -
 * is the difference between a mod author reading a warning and a log nobody can use. That rule lives in six lines and
 * is exactly the kind of six lines that gets replaced by a plain log call during a later edit, so it is testable on
 * its own.</p>
 *
 * <p><b>Why a sink rather than a logger.</b> A test can count what was said without configuring Log4j, and the same
 * class serves any caller that wants the rule rather than the logging.</p>
 */
final class ReportOnce {

    private final Consumer<String> sink;
    private final Set<String> said = ConcurrentHashMap.newKeySet();

    ReportOnce(Consumer<String> sink) {
        this.sink = sink;
    }

    /**
     * Says {@code message} unless something of this {@code kind} has been said already.
     *
     * @return whether it was said, which is what a test asserts and what a caller uses to decide whether to elaborate
     */
    boolean say(String kind, String message) {
        if (said.add(kind)) {
            sink.accept(message);
            return true;
        }
        return false;
    }

    /** How many kinds have been said, for a caller that wants to report the total once at shutdown. */
    int kinds() {
        return said.size();
    }
}
