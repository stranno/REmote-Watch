package io.github.remotewatch.firetv;

import io.github.remotewatch.core.AppShortcut;
import org.junit.Test;
import static org.junit.Assert.*;
import java.util.List;

public final class FireAppCatalogTest {
    @Test public void parseNamedInstalledAppsAndIgnoreTilesAndDuplicates() throws Exception {
        String payload = """
                {"apps":[
                 {"appId":"org.xbmc.kodi","name":"Kodi","isInstalled":true,"tvIconArt":"unused"},
                 {"appId":"relay.app","name":"Relay"},
                 {"appId":"relay.app","name":"duplicate"},
                 {"appId":"com.tile.foo","isShortcutApp":true},
                 {"appId":"com.missing.foo","isInstalled":false},
                 {"appId":"bad/path"}
                ]}
                """;
        List<AppShortcut> apps = FireTvBackend.parseApps(payload);
        assertEquals(2, apps.size());
        assertEquals("org.xbmc.kodi", apps.get(0).target());
        assertEquals("relay.app", apps.get(1).target());
    }
    @Test public void bareArrayAlsoSupported() throws Exception {
        assertEquals("relay.app", FireTvBackend.parseApps("[{\"appId\":\"relay.app\"}]").get(0).target());
    }

    @Test public void missingOrNonTextNamesUsePackageId() throws Exception {
        List<AppShortcut> apps = FireTvBackend.parseApps("""
                [{"appId":"org.example.tv","name":123},{"appId":"relay.app","name":null}]
                """);
        assertEquals(2, apps.size());
        for (AppShortcut app : apps) assertEquals(app.target(), app.label());
    }
}
