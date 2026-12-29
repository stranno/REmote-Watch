package io.github.remotewatch.core;

import java.util.Set;
import java.util.List;
import java.io.IOException;

/** Blocking operations. Invoke from a worker thread; never from the UI thread. */
public interface RemoteBackend {
    String name();
    Set<RemoteKey> capabilities() throws Exception;
    void press(RemoteKey key, CommandGuard guard) throws Exception;
    void ping() throws Exception;
    default void launchApp(String target, CommandGuard guard) throws Exception { throw new IOException("App launch is not supported."); }
    default List<AppShortcut> listApps() throws Exception { throw new IOException("Installed apps are not available."); }

}
