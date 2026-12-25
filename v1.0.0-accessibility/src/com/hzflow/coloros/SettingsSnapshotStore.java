package com.hzflow.coloros;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;

/**
 * Atomically snapshots and restores original Android/ColorOS refresh rate keys.
 * Explicitly models ABSENT keys so restoring never pollutes Settings tables.
 */
public class SettingsSnapshotStore {
    private static final String PREFS = "hzflow_snapshot";
    private static final String ABSENT = "__HZFLOW_ABSENT__";

    public static final String KEY_PEAK = "peak_refresh_rate";
    public static final String KEY_MIN = "min_refresh_rate";
    public static final String KEY_OPLUS_RATE = "oplus_customize_screen_refresh_rate";
    public static final String KEY_CHOICE_MODE = "choice_mode_rate";

    private static final String K_ACTIVE = "override_active";
    private static final String K_PKG = "override_pkg";
    private static final String K_HZ = "override_hz";
    private static final String K_SYS_PEAK = "snap_sys_peak";
    private static final String K_SYS_MIN = "snap_sys_min";
    private static final String K_SEC_OPLUS = "snap_sec_oplus";
    private static final String K_SEC_CHOICE = "snap_sec_choice";

    private final Context context;
    private final SharedPreferences prefs;

    public SettingsSnapshotStore(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public synchronized boolean hasActiveSnapshot() {
        return prefs.getBoolean(K_ACTIVE, false);
    }

    public synchronized String getActivePackage() {
        return prefs.getString(K_PKG, null);
    }

    public synchronized int getActiveHz() {
        return prefs.getInt(K_HZ, 0);
    }

    /**
     * Captures current device settings ONLY when no override is currently active.
     * Uses synchronous commit() so crash/reboot restoration is always reliable.
     */
    public synchronized void captureIfNeeded(String targetPkg, int targetHz) {
        if (hasActiveSnapshot()) {
            prefs.edit()
                    .putString(K_PKG, targetPkg)
                    .putInt(K_HZ, targetHz)
                    .commit();
            return;
        }
        ContentResolver cr = context.getContentResolver();
        String peak = readSystem(cr, KEY_PEAK);
        String min = readSystem(cr, KEY_MIN);
        String oplus = readSecure(cr, KEY_OPLUS_RATE);
        String choice = readSecure(cr, KEY_CHOICE_MODE);

        prefs.edit()
                .putBoolean(K_ACTIVE, true)
                .putString(K_PKG, targetPkg)
                .putInt(K_HZ, targetHz)
                .putString(K_SYS_PEAK, peak != null ? peak : ABSENT)
                .putString(K_SYS_MIN, min != null ? min : ABSENT)
                .putString(K_SEC_OPLUS, oplus != null ? oplus : ABSENT)
                .putString(K_SEC_CHOICE, choice != null ? choice : ABSENT)
                .commit();
    }

    public synchronized void updateActiveTarget(String targetPkg, int targetHz) {
        if (!hasActiveSnapshot()) return;
        prefs.edit()
                .putString(K_PKG, targetPkg)
                .putInt(K_HZ, targetHz)
                .commit();
    }

    /**
     * Restores exact snapshotted values back to Settings.System and Settings.Secure.
     * Deletes keys that did not exist before the override.
     */
    public synchronized RestoreResult restore(boolean canWriteSystem, boolean canWriteSecure) {
        if (!hasActiveSnapshot()) {
            return new RestoreResult(false, "No active snapshot");
        }
        ContentResolver cr = context.getContentResolver();
        String peak = prefs.getString(K_SYS_PEAK, ABSENT);
        String min = prefs.getString(K_SYS_MIN, ABSENT);
        String oplus = prefs.getString(K_SEC_OPLUS, ABSENT);
        String choice = prefs.getString(K_SEC_CHOICE, ABSENT);

        int restored = 0;
        int errors = 0;

        if (canWriteSystem) {
            if (writeOrDeleteSystem(cr, KEY_PEAK, peak)) restored++; else errors++;
            if (writeOrDeleteSystem(cr, KEY_MIN, min)) restored++; else errors++;
        }
        if (canWriteSecure) {
            if (writeOrDeleteSecure(cr, KEY_OPLUS_RATE, oplus)) restored++; else errors++;
            if (writeOrDeleteSecure(cr, KEY_CHOICE_MODE, choice)) restored++; else errors++;
        }

        prefs.edit()
                .putBoolean(K_ACTIVE, false)
                .remove(K_PKG)
                .remove(K_HZ)
                .remove(K_SYS_PEAK)
                .remove(K_SYS_MIN)
                .remove(K_SEC_OPLUS)
                .remove(K_SEC_CHOICE)
                .commit();

        return new RestoreResult(errors == 0,
                "Restored " + restored + " keys" + (errors > 0 ? " (" + errors + " errors)" : ""));
    }

    public static String readSystem(ContentResolver cr, String key) {
        try {
            return Settings.System.getString(cr, key);
        } catch (Throwable t) {
            return null;
        }
    }

    public static String readSecure(ContentResolver cr, String key) {
        try {
            return Settings.Secure.getString(cr, key);
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean writeSystem(ContentResolver cr, String key, String value) {
        try {
            return Settings.System.putString(cr, key, value);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean writeSecure(ContentResolver cr, String key, String value) {
        try {
            return Settings.Secure.putString(cr, key, value);
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean writeOrDeleteSystem(ContentResolver cr, String key, String snapValue) {
        try {
            if (ABSENT.equals(snapValue)) {
                try {
                    cr.delete(Settings.System.getUriFor(key), null, null);
                    return true;
                } catch (Throwable ignored) {
                    return Settings.System.putString(cr, key, null);
                }
            }
            return Settings.System.putString(cr, key, snapValue);
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean writeOrDeleteSecure(ContentResolver cr, String key, String snapValue) {
        try {
            if (ABSENT.equals(snapValue)) {
                try {
                    cr.delete(Settings.Secure.getUriFor(key), null, null);
                    return true;
                } catch (Throwable ignored) {
                    return Settings.Secure.putString(cr, key, null);
                }
            }
            return Settings.Secure.putString(cr, key, snapValue);
        } catch (Throwable t) {
            return false;
        }
    }

    public String describeCurrentSettings() {
        ContentResolver cr = context.getContentResolver();
        return "peak_refresh_rate = " + formatVal(readSystem(cr, KEY_PEAK)) + "\n"
                + "min_refresh_rate  = " + formatVal(readSystem(cr, KEY_MIN)) + "\n"
                + "oplus_customize_screen_refresh_rate = " + formatVal(readSecure(cr, KEY_OPLUS_RATE)) + "\n"
                + "choice_mode_rate  = " + formatVal(readSecure(cr, KEY_CHOICE_MODE));
    }

    private String formatVal(String v) {
        return v == null ? "<unset>" : v;
    }

    public static final class RestoreResult {
        public final boolean ok;
        public final String message;

        public RestoreResult(boolean ok, String message) {
            this.ok = ok;
            this.message = message;
        }
    }
}
