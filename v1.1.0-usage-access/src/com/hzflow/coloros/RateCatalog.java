package com.hzflow.coloros;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.view.Display;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Queries real display hardware refresh rates and maps them to ColorOS / Realme UI rate IDs.
 *
 * Verified ColorOS 17 OplusRefreshRateConfigs rateId enum:
 *   0 = Auto, 1 = 90Hz, 2 = 60Hz, 3 = 120Hz, 4 = 144Hz, 7 = 165Hz, 8 = 185Hz
 */
public final class RateCatalog {

    private RateCatalog() {}

    public static List<Integer> getSupportedRates(Context context) {
        Set<Integer> rates = new TreeSet<>();
        Display display = getPrimaryDisplay(context);
        if (display != null) {
            Display.Mode[] modes = display.getSupportedModes();
            if (modes != null) {
                for (Display.Mode mode : modes) {
                    int hz = Math.round(mode.getRefreshRate());
                    if (hz >= 58 && hz <= 240) {
                        rates.add(normalizeHz(hz));
                    }
                }
            }
            int current = Math.round(display.getRefreshRate());
            if (current >= 58 && current <= 240) {
                rates.add(normalizeHz(current));
            }
        }
        if (rates.isEmpty()) {
            rates.add(60);
            rates.add(90);
            rates.add(120);
        }
        return new ArrayList<>(rates);
    }

    public static int getMaxRate(Context context) {
        List<Integer> list = getSupportedRates(context);
        return list.isEmpty() ? 120 : Collections.max(list);
    }

    public static int getMinRate(Context context) {
        List<Integer> list = getSupportedRates(context);
        return list.isEmpty() ? 60 : Collections.min(list);
    }

    public static float getCurrentRefreshRate(Context context) {
        Display display = getPrimaryDisplay(context);
        if (display == null) return 60f;
        try {
            Display.Mode active = display.getMode();
            if (active != null && active.getRefreshRate() > 0f) {
                return active.getRefreshRate();
            }
        } catch (Throwable ignored) {}
        return display.getRefreshRate();
    }

    public static Display getPrimaryDisplay(Context context) {
        DisplayManager dm = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
        if (dm == null) return null;
        Display d = dm.getDisplay(Display.DEFAULT_DISPLAY);
        if (d != null) return d;
        Display[] all = dm.getDisplays();
        return (all != null && all.length > 0) ? all[0] : null;
    }

    public static String describeModes(Context context) {
        Display display = getPrimaryDisplay(context);
        if (display == null) return "No primary display found";
        Display.Mode[] modes = display.getSupportedModes();
        if (modes == null || modes.length == 0) return "None reported";
        StringBuilder sb = new StringBuilder();
        Display.Mode active = display.getMode();
        for (Display.Mode m : modes) {
            boolean isActive = (active != null && active.getModeId() == m.getModeId());
            sb.append(isActive ? "* " : "  ")
              .append("mode=").append(m.getModeId())
              .append(" ").append(m.getPhysicalWidth()).append("x").append(m.getPhysicalHeight())
              .append(" @ ").append(String.format(java.util.Locale.US, "%.2f", m.getRefreshRate()))
              .append("Hz\n");
        }
        return sb.toString().trim();
    }

    /**
     * Rounds near-integer refresh rates reported by panels (e.g., 59.94 -> 60, 119.88 -> 120).
     */
    public static int normalizeHz(int raw) {
        if (Math.abs(raw - 60) <= 2) return 60;
        if (Math.abs(raw - 90) <= 2) return 90;
        if (Math.abs(raw - 120) <= 2) return 120;
        if (Math.abs(raw - 144) <= 2) return 144;
        if (Math.abs(raw - 165) <= 2) return 165;
        if (Math.abs(raw - 185) <= 2) return 185;
        if (Math.abs(raw - 240) <= 2) return 240;
        return raw;
    }

    /**
     * Maps target Hz to ColorOS 17 / Realme UI oplus_customize_screen_refresh_rate & IOplusScreenMode rateId.
     */
    public static int hzToOplusRateId(int hz) {
        int n = normalizeHz(hz);
        switch (n) {
            case 60:  return 2; // Standard
            case 90:  return 1; // Medium / 90 Hz
            case 120: return 3; // High / 120 Hz
            case 144: return 4; // Ultra / 144 Hz
            case 165: return 7; // Extreme / 165 Hz
            case 185: return 8; // Max / 185 Hz
            default:  return 0; // Auto / Default
        }
    }

    public static String oplusRateIdLabel(int rateId) {
        switch (rateId) {
            case 0: return "Auto (0)";
            case 1: return "90 Hz (1)";
            case 2: return "60 Hz (2)";
            case 3: return "120 Hz (3)";
            case 4: return "144 Hz (4)";
            case 7: return "165 Hz (7)";
            case 8: return "185 Hz (8)";
            default: return "Unknown (" + rateId + ")";
        }
    }

    public static int colorForHz(Context context, int hz) {
        int n = normalizeHz(hz);
        if (n <= 60) return context.getColor(R.color.hz_60);
        if (n <= 90) return context.getColor(R.color.hz_90);
        if (n <= 120) return context.getColor(R.color.hz_120);
        if (n <= 144) return context.getColor(R.color.hz_144);
        return context.getColor(R.color.hz_165);
    }
}
