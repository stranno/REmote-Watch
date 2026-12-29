package io.github.remotewatch.googletv;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class StartupAlertTest {
    @Test public void onlyKnownAlertNamesReachDiagnostics() {
        assertEquals("UNKNOWN_CA", StartupAlert.classify(new Exception("TLS alert unknown_ca from private host")));
        assertEquals("UNCLASSIFIED", StartupAlert.classify(new Exception("Connection closed by private host")));
        assertEquals("UNCLASSIFIED", StartupAlert.classify(new Exception()));
    }
}
