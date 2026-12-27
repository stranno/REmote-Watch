package io.github.remotewatch.core;

import java.util.Set;

/** Blocking operations. Invoke from a worker thread; never from the UI thread. */
public interface RemoteBackend {
    String name();
    Set<RemoteKey> capabilities() throws Exception;
    void press(RemoteKey key) throws Exception;
    void ping() throws Exception;
}
