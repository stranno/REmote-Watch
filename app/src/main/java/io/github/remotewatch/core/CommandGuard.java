package io.github.remotewatch.core;

import java.io.IOException;

/** Capture the UI generation at input time. Check again after blocking setup,
 * before handing a command to the transport. Never retry a write. */
@FunctionalInterface
public interface CommandGuard {
    CommandGuard UNRESTRICTED = () -> true;

    boolean current();

    default void check() throws IOException {
        if (!current()) throw new IOException("Remote inactive. Try again.");
    }
}
