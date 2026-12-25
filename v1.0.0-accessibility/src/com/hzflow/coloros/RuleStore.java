package com.hzflow.coloros;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * Stores per-app refresh rate rules and global toggle state in SharedPreferences.
 * Format for each entry: "pkg" -> "hz:bypassFlag" (e.g. "120:1", "90:0", "60:0").
 */
public class RuleStore {
    private static final String PREFS_NAME = "hzflow_rules";
    private static final String KEY_ENABLED = "__global_enabled__";
    private static final String KEY_PREFIX = "rule_";

    public static final class AppRule {
        public final String packageName;
        public final int hz;
        public final boolean forceBypass;

        public AppRule(String packageName, int hz, boolean forceBypass) {
            this.packageName = packageName;
            this.hz = hz;
            this.forceBypass = forceBypass;
        }
    }

    public interface Listener {
        void onRulesChanged();
    }

    private final SharedPreferences prefs;
    private final Map<String, AppRule> cache = new HashMap<>();
    private final Set<Listener> listeners = new CopyOnWriteArraySet<>();

    public RuleStore(Context context) {
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        reload();
    }

    public final synchronized void reload() {
        cache.clear();
        Map<String, ?> all = prefs.getAll();
        for (Map.Entry<String, ?> entry : all.entrySet()) {
            String key = entry.getKey();
            if (!key.startsWith(KEY_PREFIX)) continue;
            Object val = entry.getValue();
            if (!(val instanceof String)) continue;
            String pkg = key.substring(KEY_PREFIX.length());
            AppRule parsed = parse(pkg, (String) val);
            if (parsed != null && parsed.hz > 0) {
                cache.put(pkg, parsed);
            }
        }
    }

    private AppRule parse(String pkg, String raw) {
        try {
            String[] parts = raw.split(":");
            int hz = Integer.parseInt(parts[0]);
            boolean bypass = parts.length > 1 && "1".equals(parts[1]);
            return new AppRule(pkg, hz, bypass);
        } catch (Throwable t) {
            return null;
        }
    }

    public boolean isGlobalEnabled() {
        return prefs.getBoolean(KEY_ENABLED, true);
    }

    public void setGlobalEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_ENABLED, enabled).apply();
        notifyListeners();
    }

    public synchronized AppRule getRule(String packageName) {
        if (packageName == null) return null;
        return cache.get(packageName);
    }

    public synchronized Map<String, AppRule> getAllRules() {
        return Collections.unmodifiableMap(new HashMap<>(cache));
    }

    public synchronized int getRuleCount() {
        return cache.size();
    }

    public synchronized void setRule(String packageName, int hz, boolean forceBypass) {
        if (packageName == null || packageName.isEmpty()) return;
        if (hz <= 0) {
            removeRule(packageName);
            return;
        }
        AppRule rule = new AppRule(packageName, hz, forceBypass);
        cache.put(packageName, rule);
        prefs.edit()
                .putString(KEY_PREFIX + packageName, hz + ":" + (forceBypass ? "1" : "0"))
                .apply();
        notifyListeners();
    }

    public synchronized void removeRule(String packageName) {
        if (packageName == null) return;
        cache.remove(packageName);
        prefs.edit().remove(KEY_PREFIX + packageName).apply();
        notifyListeners();
    }

    public synchronized void clearAllRules() {
        SharedPreferences.Editor ed = prefs.edit();
        for (String pkg : cache.keySet()) {
            ed.remove(KEY_PREFIX + pkg);
        }
        cache.clear();
        ed.apply();
        notifyListeners();
    }

    public void addListener(Listener l) {
        if (l != null) listeners.add(l);
    }

    public void removeListener(Listener l) {
        if (l != null) listeners.remove(l);
    }

    private void notifyListeners() {
        for (Listener l : listeners) {
            try {
                l.onRulesChanged();
            } catch (Throwable ignored) {}
        }
    }
}
