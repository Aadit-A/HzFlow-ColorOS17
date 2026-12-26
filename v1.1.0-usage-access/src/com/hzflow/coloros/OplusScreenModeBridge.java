package com.hzflow.coloros;

import android.content.Context;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

/**
 * Dynamic runtime bridge to ColorOS / Realme UI's native "oplusscreenmode" system service
 * (IOplusScreenMode). Discovers interface descriptor, methods, and Binder transaction IDs
 * dynamically so firmware OTAs never cause hardcoded crashes.
 *
 * Supports:
 *   1. requestRefreshRateWithToken(...)  -- auto-released Binder-token display rate vote
 *   2. requestGameRefreshRate(pkg, id)   -- ColorOS native per-app refresh rate override
 */
public class OplusScreenModeBridge {
    private static final String SERVICE_NAME = "oplusscreenmode";
    private static final String[] STUB_CANDIDATES = {
            "com.oplus.screenmode.IOplusScreenMode$Stub",
            "com.oplus.screenmode.IOplusScreenMode",
            "android.os.IOplusScreenMode$Stub",
            "com.color.screenmode.IOplusScreenMode$Stub"
    };

    private final Context context;
    private final IBinder voteToken = new Binder();
    private final Set<String> pinnedPackages = new HashSet<>();

    private boolean probed = false;
    private IBinder rawBinder;
    private Object proxyInterface;
    private Class<?> stubClass;
    private String descriptor;

    private Method tokenMethod;
    private Method gameRateMethod;
    private int txToken = -1;
    private int txGameRate = -1;

    private boolean tokenVoteActive = false;
    private int lastVoteRateId = 0;
    private String lastStatus = "Not probed yet";

    public OplusScreenModeBridge(Context context) {
        this.context = context.getApplicationContext();
    }

    public synchronized void probeIfNeeded() {
        if (probed) return;
        probed = true;
        probe();
    }

    public synchronized void probe() {
        rawBinder = null;
        proxyInterface = null;
        stubClass = null;
        descriptor = null;
        tokenMethod = null;
        gameRateMethod = null;
        txToken = -1;
        txGameRate = -1;

        try {
            Class<?> smClass = Class.forName("android.os.ServiceManager");
            Method getService = smClass.getMethod("getService", String.class);
            Object svc = getService.invoke(null, SERVICE_NAME);
            if (svc instanceof IBinder) {
                rawBinder = (IBinder) svc;
                try {
                    descriptor = rawBinder.getInterfaceDescriptor();
                } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            lastStatus = "ServiceManager lookup blocked: " + t.getClass().getSimpleName();
        }

        // Try loading Stub class via default classloader
        for (String name : STUB_CANDIDATES) {
            try {
                stubClass = Class.forName(name);
                break;
            } catch (Throwable ignored) {}
        }

        // Try resolving descriptor from Stub if rawBinder didn't return one
        if (stubClass != null) {
            if (descriptor == null || descriptor.isEmpty()) {
                try {
                    Field f = stubClass.getDeclaredField("DESCRIPTOR");
                    f.setAccessible(true);
                    Object v = f.get(null);
                    if (v instanceof String) descriptor = (String) v;
                } catch (Throwable ignored) {}
            }
            // Dynamically read TRANSACTION_* codes (OTA-safe!)
            txToken = findTransactionCode(stubClass,
                    "TRANSACTION_requestRefreshRateWithToken",
                    "TRANSACTION_requestRefreshRate");
            txGameRate = findTransactionCode(stubClass,
                    "TRANSACTION_requestGameRefreshRate",
                    "TRANSACTION_setRefreshRate");

            // Try asInterface(rawBinder)
            if (rawBinder != null) {
                try {
                    Method asInterface = stubClass.getMethod("asInterface", IBinder.class);
                    proxyInterface = asInterface.invoke(null, rawBinder);
                } catch (Throwable ignored) {}
            }

            // Discover usable method signatures on the proxy (or stub interface)
            Class<?> inspectClass = proxyInterface != null ? proxyInterface.getClass() : stubClass;
            tokenMethod = findMethodByName(inspectClass, "requestRefreshRateWithToken");
            gameRateMethod = findMethodByName(inspectClass, "requestGameRefreshRate");
        }

        if (rawBinder == null) {
            lastStatus = "oplusscreenmode service unavailable (non-ColorOS or restricted)";
        } else if (proxyInterface != null && (tokenMethod != null || gameRateMethod != null)) {
            lastStatus = "Ready (IOplusScreenMode proxy active)";
        } else if (txToken > 0 || txGameRate > 0) {
            lastStatus = "Ready (Binder transact codes discovered)";
        } else {
            lastStatus = "Service found, methods hidden (using Settings fallback)";
        }
    }

    public synchronized boolean isServicePresent() {
        probeIfNeeded();
        return rawBinder != null;
    }

    public synchronized boolean isNativeCallable() {
        probeIfNeeded();
        return rawBinder != null && (
                (proxyInterface != null && (tokenMethod != null || gameRateMethod != null))
                        || txToken > 0 || txGameRate > 0
        );
    }

    public synchronized String getLastStatus() {
        probeIfNeeded();
        return lastStatus;
    }

    /**
     * Applies a foreground refresh rate vote + optional per-app game rate override.
     * Returns true if at least one native Oplus channel accepted the call.
     */
    public synchronized boolean applyForApp(String packageName, int hz, boolean forceGameOverride) {
        probeIfNeeded();
        if (rawBinder == null) return false;

        int rateId = RateCatalog.hzToOplusRateId(hz);
        boolean anyOk = false;

        // 1. Binder-token vote (auto-cleared when released or if process dies)
        if (invokeTokenVote(true, rateId)) {
            tokenVoteActive = true;
            lastVoteRateId = rateId;
            anyOk = true;
        }

        // 2. Per-app native override (matches Realme UI / ColorOS per-app engine)
        if (forceGameOverride && packageName != null && !packageName.isEmpty()) {
            if (invokeGameRate(packageName, rateId)) {
                pinnedPackages.add(packageName);
                anyOk = true;
            }
        }

        if (anyOk) {
            lastStatus = "Applied native rateId=" + rateId + " (" + hz + "Hz)";
        }
        return anyOk;
    }

    /**
     * Releases any active Binder token vote and clears tracked per-app overrides
     * so nothing else on the device is affected.
     */
    public synchronized boolean releaseAll() {
        probeIfNeeded();
        boolean anyOk = false;

        if (tokenVoteActive) {
            if (invokeTokenVote(false, lastVoteRateId)) {
                anyOk = true;
            }
            // Also send 0 (auto) safely as release fallback
            invokeTokenVote(false, 0);
            tokenVoteActive = false;
            lastVoteRateId = 0;
        }

        if (!pinnedPackages.isEmpty()) {
            Set<String> copy = new HashSet<>(pinnedPackages);
            pinnedPackages.clear();
            for (String pkg : copy) {
                if (invokeGameRate(pkg, 0)) {
                    anyOk = true;
                }
            }
        }

        if (anyOk) {
            lastStatus = "Released native override cleanly";
        }
        return anyOk;
    }

    public synchronized void clearPackageOverride(String packageName) {
        probeIfNeeded();
        if (packageName == null || rawBinder == null) return;
        invokeGameRate(packageName, 0);
        pinnedPackages.remove(packageName);
    }

    public synchronized void clearIfPinned(String packageName) {
        if (packageName == null || !pinnedPackages.contains(packageName)) return;
        probeIfNeeded();
        if (rawBinder == null) return;
        invokeGameRate(packageName, 0);
        pinnedPackages.remove(packageName);
    }

    private boolean invokeTokenVote(boolean open, int rateId) {
        if (proxyInterface != null && tokenMethod != null) {
            try {
                Class<?>[] p = tokenMethod.getParameterTypes();
                Object[] args = buildTokenArgs(p, open, rateId);
                if (args != null) {
                    tokenMethod.invoke(proxyInterface, args);
                    return true;
                }
            } catch (Throwable ignored) {}
        }

        // Raw Binder transact fallback using dynamically discovered transaction code
        if (rawBinder != null && txToken > 0 && descriptor != null && !descriptor.isEmpty()) {
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(descriptor);
                data.writeInt(open ? 1 : 0);
                data.writeInt(rateId);
                data.writeStrongBinder(voteToken);
                boolean ok = rawBinder.transact(txToken, data, reply, 0);
                reply.readException();
                return ok;
            } catch (Throwable ignored) {
            } finally {
                data.recycle();
                reply.recycle();
            }
        }
        return false;
    }

    private boolean invokeGameRate(String pkg, int rateId) {
        if (proxyInterface != null && gameRateMethod != null) {
            try {
                Class<?>[] p = gameRateMethod.getParameterTypes();
                Object[] args = buildGameRateArgs(p, pkg, rateId);
                if (args != null) {
                    gameRateMethod.invoke(proxyInterface, args);
                    return true;
                }
            } catch (Throwable ignored) {}
        }

        if (rawBinder != null && txGameRate > 0 && descriptor != null && !descriptor.isEmpty()) {
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(descriptor);
                data.writeString(pkg);
                data.writeInt(rateId);
                boolean ok = rawBinder.transact(txGameRate, data, reply, 0);
                reply.readException();
                return ok;
            } catch (Throwable ignored) {
            } finally {
                data.recycle();
                reply.recycle();
            }
        }
        return false;
    }

    private Object[] buildTokenArgs(Class<?>[] p, boolean open, int rateId) {
        if (p.length == 3 && p[0] == boolean.class && p[1] == int.class && IBinder.class.isAssignableFrom(p[2])) {
            return new Object[]{open, rateId, voteToken};
        }
        if (p.length == 4 && p[0] == boolean.class && p[1] == int.class && p[2] == int.class && IBinder.class.isAssignableFrom(p[3])) {
            return new Object[]{open, rateId, 0, voteToken};
        }
        if (p.length == 4 && p[0] == boolean.class && p[1] == int.class && IBinder.class.isAssignableFrom(p[2]) && p[3] == String.class) {
            return new Object[]{open, rateId, voteToken, context.getPackageName()};
        }
        if (p.length == 2 && p[0] == int.class && IBinder.class.isAssignableFrom(p[1])) {
            return new Object[]{open ? rateId : 0, voteToken};
        }
        return null;
    }

    private Object[] buildGameRateArgs(Class<?>[] p, String pkg, int rateId) {
        if (p.length == 2 && p[0] == String.class && p[1] == int.class) {
            return new Object[]{pkg, rateId};
        }
        if (p.length == 3 && p[0] == String.class && p[1] == int.class && p[2] == boolean.class) {
            return new Object[]{pkg, rateId, rateId > 0};
        }
        if (p.length == 3 && p[0] == String.class && p[1] == int.class && p[2] == String.class) {
            return new Object[]{pkg, rateId, context.getPackageName()};
        }
        return null;
    }

    private int findTransactionCode(Class<?> cls, String... fieldNames) {
        for (String fn : fieldNames) {
            try {
                Field f = cls.getDeclaredField(fn);
                f.setAccessible(true);
                return f.getInt(null);
            } catch (Throwable ignored) {}
        }
        return -1;
    }

    private Method findMethodByName(Class<?> cls, String name) {
        for (Method m : cls.getMethods()) {
            if (name.equals(m.getName())) {
                return m;
            }
        }
        for (Method m : cls.getDeclaredMethods()) {
            if (name.equals(m.getName())) {
                m.setAccessible(true);
                return m;
            }
        }
        return null;
    }

    public synchronized String buildProbeReport() {
        probeIfNeeded();
        StringBuilder sb = new StringBuilder();
        sb.append("Service (").append(SERVICE_NAME).append("): ")
          .append(rawBinder != null ? "FOUND" : "NOT FOUND").append("\n");
        sb.append("Descriptor: ").append(descriptor != null ? descriptor : "<none>").append("\n");
        sb.append("Stub Class: ").append(stubClass != null ? stubClass.getName() : "<hidden>").append("\n");
        sb.append("Proxy Bound: ").append(proxyInterface != null ? "YES" : "NO").append("\n");
        sb.append("Token Vote: ").append(tokenMethod != null ? "Method" : (txToken > 0 ? "tx=" + txToken : "unavailable")).append("\n");
        sb.append("Game Rate : ").append(gameRateMethod != null ? "Method" : (txGameRate > 0 ? "tx=" + txGameRate : "unavailable")).append("\n");
        sb.append("Last State: ").append(lastStatus);
        return sb.toString();
    }
}
