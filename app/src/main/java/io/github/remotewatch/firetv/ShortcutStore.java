package io.github.remotewatch.firetv;

import android.content.Context;
import android.content.SharedPreferences;
import io.github.remotewatch.core.AppShortcut;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

/** Only the user's chosen labels and targets, grouped by saved-device ID. No icons or catalog cache. */
public final class ShortcutStore {
    private static final int LIMIT = 12;
    private final SharedPreferences preferences;
    public ShortcutStore(Context context) {
        preferences = context.getSharedPreferences("app_shortcuts", Context.MODE_PRIVATE);
    }
    public List<AppShortcut> load(String deviceId) {
        List<AppShortcut> output = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(preferences.getString(deviceId, "[]"));
            for (int i = 0; i < Math.min(array.length(), LIMIT); i++) {
                JSONObject object = array.getJSONObject(i);
                try { output.add(new AppShortcut(object.getString("label"), object.getString("target"))); }
                catch (IllegalArgumentException ignored) {}
            }
        } catch (Exception ignored) { /* invalid local metadata never affects pairing */ }
        return output;
    }
    public boolean pin(String id, AppShortcut shortcut) {
        List<AppShortcut> values = load(id);
        for (int i = 0; i < values.size(); i++) {
            if (values.get(i).target().equals(shortcut.target())) {
                values.set(i, shortcut);
                return save(id, values);
            }
        }
        if (values.size() >= LIMIT) return false;
        values.add(shortcut);
        return save(id, values);
    }
    public boolean edit(String id, String previous, AppShortcut replacement, int step) {
        List<AppShortcut> values = load(id);
        int index = -1;
        for (int i = 0; i < values.size(); i++) {
            String target = values.get(i).target();
            if (previous.equals(target)) index = i;
            else if (replacement.target().equals(target)) return false;
        }
        if (index < 0) return false;
        values.set(index, replacement);
        int next = index + step;
        if (next >= 0 && next < values.size()) java.util.Collections.swap(values, index, next);
        return save(id, values);
    }

    public void unpin(String id, String target) {
        List<AppShortcut> values = load(id);
        values.removeIf(item -> item.target().equals(target));
        save(id, values);
    }
    public void forget(String id) { preferences.edit().remove(id).apply(); }
    private boolean save(String id, List<AppShortcut> values) {
        try {
            JSONArray array = new JSONArray();
            for (AppShortcut s : values) array.put(new JSONObject().put("label", s.label()).put("target", s.target()));
            preferences.edit().putString(id, array.toString()).apply();
            return true;
        } catch (Exception ignored) { return false; }
    }
}
