package com.hzflow.coloros;

import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.provider.Settings;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Locale;

/**
 * Coordinates seamless switching and instant restoration across ColorOS 17's layered APIs:
 *   Layer 1: Oplus native oplusscreenmode Binder service (token vote + per-app game rate)
 *   Layer 2: Settings.System (peak_refresh_rate / min_refresh_rate) using ColorOS '1.0' max-bypass
 *   Layer 3: Settings.Secure (oplus_customize_screen_refresh_rate) via WRITE_SECURE_SETTINGS
 *
 * Always snapshots the user's baseline settings before overriding and restores them immediately
 * when exiting, minimizing, switching to an unconfigured app, locking the screen, or enabling
 * Battery Saver.
 */
public class RefreshController {
    private static final int MAX_LOGS = 40;

    private final Context context;
    private final RuleStore ruleStore;
    private final SettingsSnapshotStore snapshotStore;
    private final OplusScreenModeBridge oplusBridge;

    private final Deque<String> logs = new ArrayDeque<>();
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm:ss", Locale.US);

    private String currentOverridePkg = null;
    private int currentOverrideHz = 0;
    private String lastChannel = "Idle";

    public RefreshController(Context context,
                             RuleStore ruleStore,
                             SettingsSnapshotStore snapshotStore,
                             OplusScreenModeBridge oplusBridge) {
        this.context = context.getApplicationContext();
        this.ruleStore = ruleStore;
        this.snapshotStore = snapshotStore;
        this.oplusBridge = oplusBridge;
    }

    public boolean canWriteSystemSettings() {
        return Settings.System.canWrite(context);
    }

    public boolean canWriteSecureSettings() {
        return context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS")
                == PackageManager.PERMISSION_GRANTED;
    }

    public synchronized String getCurrentOverridePackage() {
        return currentOverridePkg;
    }

    public synchronized int getCurrentOverrideHz() {
        return currentOverrideHz;
    }

    public synchronized String getLastChannel() {
        return lastChannel;
    }

    /**
     * Switches display refresh rate for the given foreground app rule.
     */
    public synchronized boolean applyForPackage(String packageName, RuleStore.AppRule rule) {
        return applyForPackage(packageName, rule, false, false);
    }

    /**
     * Switches (or forcefully re-applies) display refresh rate for the given foreground app rule.
     *
     * @param forceReapply       Bypass the same-package short-circuit so ColorOS re-applies native
     *                           and Settings overrides after a floating/ZoomWindow transition.
     * @param keepPreviousNative Keep the previous app's native override pinned while it remains
     *                           visible underneath a floating window (always cleared once it stops
     *                           or on restoreDefault()).
     */
    public synchronized boolean applyForPackage(String packageName,
                                                RuleStore.AppRule rule,
                                                boolean forceReapply,
                                                boolean keepPreviousNative) {
        if (packageName == null || rule == null || rule.hz <= 0) return false;
        boolean sameTarget = packageName.equals(currentOverridePkg) && rule.hz == currentOverrideHz;
        if (sameTarget && !forceReapply) {
            return true;
        }

        int maxHz = RateCatalog.getMaxRate(context);
        int targetHz = Math.min(rule.hz, maxHz);
        boolean isMax = targetHz >= maxHz;
        boolean useColorOsMaxBypass = isMax && rule.forceBypass;

        // Snapshot true baseline ONLY if we aren't already overriding another app
        snapshotStore.captureIfNeeded(packageName, targetHz);

        // If switching directly from another configured app that is no longer visible, clear its native override
        if (!keepPreviousNative && currentOverridePkg != null && !currentOverridePkg.equals(packageName)) {
            oplusBridge.clearPackageOverride(currentOverridePkg);
        }

        List<String> channels = new ArrayList<>();

        // Layer 1: Native OplusScreenMode Binder bridge (matches Realme UI / ColorOS engine)
        boolean nativeOk = oplusBridge.applyForApp(packageName, targetHz, rule.forceBypass);
        if (nativeOk) {
            channels.add("OplusNative");
        }

        // Layer 2: Settings.System (peak_refresh_rate & min_refresh_rate)
        // ColorOS 16/17 special rule: value "1.0" unlocks max panel Hz across non-whitelisted apps!
        ContentResolver cr = context.getContentResolver();
        boolean canSys = canWriteSystemSettings();
        boolean canSec = canWriteSecureSettings();
        boolean sysOk = false;
        boolean secOk = false;

        if (canSys) {
            String rateStr = useColorOsMaxBypass
                    ? "1.0"
                    : String.format(Locale.US, "%.1f", (float) targetHz);
            boolean pOk = SettingsSnapshotStore.writeSystem(cr, SettingsSnapshotStore.KEY_PEAK, rateStr);
            boolean mOk = SettingsSnapshotStore.writeSystem(cr, SettingsSnapshotStore.KEY_MIN, rateStr);
            sysOk = pOk || mOk;
            if (sysOk) {
                channels.add(useColorOsMaxBypass ? "Sys(1.0)" : "Sys(" + targetHz + ")");
            }
        }

        // Layer 3: Settings.Secure (oplus_customize_screen_refresh_rate)
        if (canSec) {
            String rateIdStr = String.valueOf(RateCatalog.hzToOplusRateId(targetHz));
            secOk = SettingsSnapshotStore.writeSecure(cr, SettingsSnapshotStore.KEY_OPLUS_RATE, rateIdStr);
            // Also try choice_mode_rate on ColorOS 17 if key exists
            if (SettingsSnapshotStore.readSecure(cr, SettingsSnapshotStore.KEY_CHOICE_MODE) != null) {
                SettingsSnapshotStore.writeSecure(cr, SettingsSnapshotStore.KEY_CHOICE_MODE, rateIdStr);
            }
            if (secOk) {
                channels.add("OplusSecure(" + rateIdStr + ")");
            }
        }

        // If WRITE_SECURE_SETTINGS is granted, ColorOS often also lets it write System even without WRITE_SETTINGS
        if (!sysOk && canSec) {
            String rateStr = useColorOsMaxBypass
                    ? "1.0"
                    : String.format(Locale.US, "%.1f", (float) targetHz);
            boolean pOk = SettingsSnapshotStore.writeSystem(cr, SettingsSnapshotStore.KEY_PEAK, rateStr);
            boolean mOk = SettingsSnapshotStore.writeSystem(cr, SettingsSnapshotStore.KEY_MIN, rateStr);
            if (pOk || mOk) {
                sysOk = true;
                channels.add(useColorOsMaxBypass ? "Sys*(1.0)" : "Sys*(" + targetHz + ")");
            }
        }

        currentOverridePkg = packageName;
        currentOverrideHz = targetHz;

        if (channels.isEmpty()) {
            lastChannel = "Permission needed";
            log("WARN " + shortPkg(packageName) + " -> " + targetHz + "Hz: grant WRITE_SECURE_SETTINGS or WRITE_SETTINGS");
            return false;
        }

        lastChannel = String.join(" + ", channels);
        log((sameTarget ? "REAPPLY " : "SET ") + shortPkg(packageName) + " -> " + targetHz + "Hz via " + lastChannel);
        return true;
    }

    /**
     * Releases a package's native override only if it was pinned and is not the active override.
     */
    public synchronized void clearPackageIfPinned(String packageName) {
        if (packageName == null || packageName.equals(currentOverridePkg)) return;
        oplusBridge.clearIfPinned(packageName);
    }

    /**
     * Immediately restores the device's original refresh rate when exiting/minimizing a configured app.
     */
    public synchronized void restoreDefault(String reason) {
        boolean hadActive = currentOverridePkg != null || snapshotStore.hasActiveSnapshot();
        if (!hadActive) return;

        String prevPkg = currentOverridePkg != null ? currentOverridePkg : snapshotStore.getActivePackage();
        oplusBridge.releaseAll();

        boolean canSys = canWriteSystemSettings() || canWriteSecureSettings();
        boolean canSec = canWriteSecureSettings();
        SettingsSnapshotStore.RestoreResult res = snapshotStore.restore(canSys, canSec);

        currentOverridePkg = null;
        currentOverrideHz = 0;
        lastChannel = "Idle (Restored)";

        log("RESTORE (" + reason + ") from " + shortPkg(prevPkg) + " | " + res.message);
    }

    /**
     * Emergency reset: releases all native tokens, clears any tracked per-app overrides,
     * and restores snapshotted settings.
     */
    public synchronized void forceRestoreDefaults() {
        oplusBridge.releaseAll();
        boolean canSys = canWriteSystemSettings() || canWriteSecureSettings();
        boolean canSec = canWriteSecureSettings();
        SettingsSnapshotStore.RestoreResult res = snapshotStore.restore(canSys, canSec);
        currentOverridePkg = null;
        currentOverrideHz = 0;
        lastChannel = "Defaults restored";
        log("FORCE RESTORE | " + res.message);
    }

    public synchronized void onRuleRemoved(String packageName) {
        oplusBridge.clearPackageOverride(packageName);
        if (packageName != null && packageName.equals(currentOverridePkg)) {
            restoreDefault("rule removed");
        }
    }

    public synchronized void log(String message) {
        String entry = timeFmt.format(new Date()) + "  " + message;
        if (logs.size() >= MAX_LOGS) {
            logs.removeFirst();
        }
        logs.addLast(entry);
    }

    public synchronized String getLogText() {
        if (logs.isEmpty()) return "No switching events yet.";
        StringBuilder sb = new StringBuilder();
        for (String line : logs) {
            sb.append(line).append("\n");
        }
        return sb.toString().trim();
    }

    private String shortPkg(String pkg) {
        if (pkg == null) return "none";
        int idx = pkg.lastIndexOf('.');
        return (idx >= 0 && idx < pkg.length() - 1) ? pkg.substring(idx + 1) : pkg;
    }
}
