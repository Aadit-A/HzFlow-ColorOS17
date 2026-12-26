package com.hzflow.coloros;

import android.app.Activity;
import android.app.AppOpsManager;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity implements RuleStore.Listener {
    private static final int FILTER_ALL = 0;
    private static final int FILTER_CUSTOM = 1;
    private static final int FILTER_GAMES = 2;
    private static final int FILTER_USER = 3;
    private static final int FILTER_SYSTEM = 4;

    private RuleStore ruleStore;
    private RefreshController controller;
    private OplusScreenModeBridge oplusBridge;

    private DisplayManager displayManager;
    private DisplayManager.DisplayListener displayListener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService loaderPool = Executors.newSingleThreadExecutor();

    private AppListAdapter adapter;
    private final List<AppEntry> allApps = new ArrayList<>();
    private List<Integer> supportedRates = new ArrayList<>();
    private int activeFilter = FILTER_ALL;
    private String searchQuery = "";
    private float density;
    private Runnable activeDialogRefresh;

    private Switch swMaster;
    private TextView tvLiveHz;
    private TextView tvPanelRange;
    private TextView tvActiveSummary;
    private View dotLive;
    private TextView pillService;
    private TextView pillOplus;
    private TextView pillPerms;
    private EditText etSearch;
    private ImageButton btnClearSearch;
    private TextView tvEmpty;
    private TextView chipAll, chipCustom, chipGames, chipUser, chipSystem;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        density = getResources().getDisplayMetrics().density;
        HzFlowApp app = HzFlowApp.get();
        ruleStore = app.getRuleStore();
        controller = app.getController();
        oplusBridge = app.getOplusBridge();

        supportedRates = RateCatalog.getSupportedRates(this);

        // Edge-to-edge system bar inset handling (Android 15/16/17 safe)
        View root = findViewById(R.id.rootContainer);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = insets.getInsets(WindowInsets.Type.systemBars()).top;
            int bottom = insets.getInsets(WindowInsets.Type.systemBars()).bottom;
            int side = (int) (16 * density);
            v.setPadding(side, top + (int) (8 * density), side, bottom);
            return insets;
        });

        bindViews();
        setupDisplayListener();
        ruleStore.addListener(this);

        // Probe ColorOS native bridge asynchronously so launch is instant
        loaderPool.execute(() -> {
            oplusBridge.probeIfNeeded();
            mainHandler.post(this::refreshStatusDashboard);
        });

        loadInstalledApps();
    }

    private void bindViews() {
        swMaster = findViewById(R.id.swMaster);
        tvLiveHz = findViewById(R.id.tvLiveHz);
        tvPanelRange = findViewById(R.id.tvPanelRange);
        tvActiveSummary = findViewById(R.id.tvActiveSummary);
        dotLive = findViewById(R.id.dotLive);
        pillService = findViewById(R.id.pillService);
        pillOplus = findViewById(R.id.pillOplus);
        pillPerms = findViewById(R.id.pillPerms);
        etSearch = findViewById(R.id.etSearch);
        btnClearSearch = findViewById(R.id.btnClearSearch);
        tvEmpty = findViewById(R.id.tvEmpty);

        chipAll = findViewById(R.id.chipAll);
        chipCustom = findViewById(R.id.chipCustom);
        chipGames = findViewById(R.id.chipGames);
        chipUser = findViewById(R.id.chipUser);
        chipSystem = findViewById(R.id.chipSystem);

        int minHz = RateCatalog.getMinRate(this);
        int maxHz = RateCatalog.getMaxRate(this);
        tvPanelRange.setText("Panel " + minHz + "–" + maxHz + " Hz");

        swMaster.setChecked(ruleStore.isGlobalEnabled());
        swMaster.setOnCheckedChangeListener((btn, checked) -> {
            ruleStore.setGlobalEnabled(checked);
            if (!checked) {
                RefreshMonitorService.stopService(this);
                controller.restoreDefault("paused in app");
            } else {
                RefreshMonitorService.startIfReady(this);
            }
            refreshStatusDashboard();
        });

        findViewById(R.id.btnSetup).setOnClickListener(v -> showSetupDialog());
        pillService.setOnClickListener(v -> showSetupDialog());
        pillOplus.setOnClickListener(v -> showSetupDialog());
        pillPerms.setOnClickListener(v -> showSetupDialog());

        chipAll.setOnClickListener(v -> setFilter(FILTER_ALL));
        chipCustom.setOnClickListener(v -> setFilter(FILTER_CUSTOM));
        chipGames.setOnClickListener(v -> setFilter(FILTER_GAMES));
        chipUser.setOnClickListener(v -> setFilter(FILTER_USER));
        chipSystem.setOnClickListener(v -> setFilter(FILTER_SYSTEM));

        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                searchQuery = s != null ? s.toString().trim().toLowerCase(Locale.US) : "";
                btnClearSearch.setVisibility(searchQuery.isEmpty() ? View.GONE : View.VISIBLE);
                applyFilterAndSort();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        btnClearSearch.setOnClickListener(v -> etSearch.setText(""));

        ListView list = findViewById(R.id.listApps);
        adapter = new AppListAdapter(this, ruleStore);
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, pos, id) -> {
            AppEntry entry = adapter.getItem(pos);
            if (entry != null) showRatePickerDialog(entry);
        });

        updateChipStyles();
    }

    private void setupDisplayListener() {
        displayManager = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
        if (displayManager == null) return;
        displayListener = new DisplayManager.DisplayListener() {
            @Override public void onDisplayAdded(int displayId) {}
            @Override public void onDisplayRemoved(int displayId) {}
            @Override public void onDisplayChanged(int displayId) {
                if (displayId == android.view.Display.DEFAULT_DISPLAY) {
                    mainHandler.post(MainActivity.this::updateLiveHz);
                }
            }
        };
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (displayManager != null && displayListener != null) {
            displayManager.registerDisplayListener(displayListener, mainHandler);
        }
        swMaster.setChecked(ruleStore.isGlobalEnabled());
        if (ruleStore.isGlobalEnabled() && RefreshMonitorService.hasUsageAccess(this)) {
            RefreshMonitorService.startIfReady(this);
        }
        updateLiveHz();
        refreshStatusDashboard();
        if (activeDialogRefresh != null) {
            activeDialogRefresh.run();
        }
        adapter.notifyDataSetChanged();
    }

    @Override
    protected void onPause() {
        if (displayManager != null && displayListener != null) {
            displayManager.unregisterDisplayListener(displayListener);
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        ruleStore.removeListener(this);
        adapter.shutdown();
        loaderPool.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onRulesChanged() {
        mainHandler.post(() -> {
            updateChipStyles();
            refreshStatusDashboard();
            applyFilterAndSort();
        });
    }

    private void updateLiveHz() {
        float hz = RateCatalog.getCurrentRefreshRate(this);
        int rounded = Math.round(hz);
        tvLiveHz.setText(rounded + " Hz");

        int color = RateCatalog.colorForHz(this, rounded);
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(color);
        dotLive.setBackground(dot);
    }

    private void refreshStatusDashboard() {
        boolean usageOk = RefreshMonitorService.hasUsageAccess(this);
        boolean svcOk = RefreshMonitorService.isRunning();
        boolean oplusOk = oplusBridge.isNativeCallable();
        boolean oplusPresent = oplusBridge.isServicePresent();
        boolean secOk = controller.canWriteSecureSettings();
        boolean sysOk = controller.canWriteSystemSettings();
        boolean enabled = ruleStore.isGlobalEnabled();
        int count = ruleStore.getRuleCount();

        if (!usageOk) {
            tvActiveSummary.setText("Tap \"Usage OFF\" below to enable auto-switching · " + count + " rules");
        } else if (!enabled) {
            tvActiveSummary.setText("Paused · " + count + " custom rules saved");
        } else if (!svcOk) {
            tvActiveSummary.setText("Starting monitor… · " + count + " custom rules");
        } else {
            tvActiveSummary.setText("Auto-switching active · " + count + " custom rule" + (count == 1 ? "" : "s"));
        }

        stylePill(pillService,
                usageOk ? (svcOk ? "Monitor ON" : "Starting") : "Usage OFF",
                (usageOk && svcOk) ? R.color.status_ok : R.color.status_warn,
                (usageOk && svcOk) ? R.color.status_ok_soft : R.color.status_warn_soft);

        stylePill(pillOplus,
                oplusOk ? "Oplus Native" : (oplusPresent ? "Oplus Partial" : "Fallback Mode"),
                oplusOk ? R.color.status_ok : R.color.status_off,
                oplusOk ? R.color.status_ok_soft : R.color.status_off_soft);

        stylePill(pillPerms,
                secOk ? "Secure OK" : (sysOk ? "Write Sys" : "ADB Setup"),
                secOk ? R.color.status_ok : (sysOk ? R.color.accent : R.color.status_warn),
                secOk ? R.color.status_ok_soft : (sysOk ? R.color.accent_soft : R.color.status_warn_soft));
    }

    private void stylePill(TextView pill, String text, int fgRes, int bgRes) {
        int fg = getColor(fgRes);
        int bg = getColor(bgRes);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(bg);
        gd.setCornerRadius(10 * density);
        gd.setStroke(Math.max(1, (int) density), (fg & 0x00FFFFFF) | 0x44000000);
        pill.setBackground(gd);
        pill.setTextColor(fg);
        pill.setText(text);
    }

    private void setFilter(int filter) {
        activeFilter = filter;
        updateChipStyles();
        applyFilterAndSort();
    }

    private void updateChipStyles() {
        int customCount = ruleStore.getRuleCount();
        chipCustom.setText(customCount > 0 ? "Custom (" + customCount + ")" : "Custom");

        applyChipStyle(chipAll, activeFilter == FILTER_ALL);
        applyChipStyle(chipCustom, activeFilter == FILTER_CUSTOM);
        applyChipStyle(chipGames, activeFilter == FILTER_GAMES);
        applyChipStyle(chipUser, activeFilter == FILTER_USER);
        applyChipStyle(chipSystem, activeFilter == FILTER_SYSTEM);
    }

    private void applyChipStyle(TextView chip, boolean active) {
        GradientDrawable gd = new GradientDrawable();
        gd.setCornerRadius(16 * density);
        if (active) {
            gd.setColor(getColor(R.color.accent_soft));
            gd.setStroke(Math.max(1, (int) density), getColor(R.color.accent_stroke));
            chip.setTextColor(getColor(R.color.accent));
        } else {
            gd.setColor(getColor(R.color.bg_surface));
            gd.setStroke(Math.max(1, (int) density), getColor(R.color.stroke_subtle));
            chip.setTextColor(getColor(R.color.text_secondary));
        }
        chip.setBackground(gd);
    }

    private void loadInstalledApps() {
        tvEmpty.setVisibility(View.VISIBLE);
        tvEmpty.setText("Loading installed apps…");
        loaderPool.execute(() -> {
            PackageManager pm = getPackageManager();
            List<ApplicationInfo> installed = pm.getInstalledApplications(0);
            String myPkg = getPackageName();
            Set<String> seen = new HashSet<>();
            List<AppEntry> loaded = new ArrayList<>();

            for (ApplicationInfo ai : installed) {
                if (ai.packageName == null || myPkg.equals(ai.packageName)) continue;
                if (!seen.add(ai.packageName)) continue;

                boolean launchable = pm.getLaunchIntentForPackage(ai.packageName) != null;
                boolean isSystem = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                        && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0;
                // Keep all launchable apps + all non-system apps
                if (!launchable && isSystem) continue;

                String label;
                try {
                    CharSequence cs = pm.getApplicationLabel(ai);
                    label = cs != null ? cs.toString() : ai.packageName;
                } catch (Throwable t) {
                    label = ai.packageName;
                }

                boolean isGame = isLikelyGame(ai);
                loaded.add(new AppEntry(label, ai.packageName, isGame, isSystem, launchable));
            }

            Collections.sort(loaded, (a, b) -> a.label.compareToIgnoreCase(b.label));

            mainHandler.post(() -> {
                allApps.clear();
                allApps.addAll(loaded);
                applyFilterAndSort();
            });
        });
    }

    private boolean isLikelyGame(ApplicationInfo ai) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && ai.category == ApplicationInfo.CATEGORY_GAME) {
            return true;
        }
        String pkg = ai.packageName.toLowerCase(Locale.US);
        return pkg.contains("supercell") || pkg.contains("tencent.ig") || pkg.contains("pubg")
                || pkg.contains("clash") || pkg.contains("codm") || pkg.contains("activision")
                || pkg.contains("freefire") || pkg.contains("mihoyo") || pkg.contains("hoyoverse")
                || pkg.contains("riotgames") || pkg.contains("mojang") || pkg.contains("roblox")
                || pkg.contains("garena") || pkg.contains("krafton") || pkg.contains("bgmi")
                || pkg.contains(".game.") || pkg.contains("games");
    }

    private void applyFilterAndSort() {
        List<AppEntry> filtered = new ArrayList<>();
        for (AppEntry e : allApps) {
            boolean hasRule = ruleStore.getRule(e.packageName) != null;
            if (activeFilter == FILTER_CUSTOM && !hasRule) continue;
            if (activeFilter == FILTER_GAMES && !e.isGame) continue;
            if (activeFilter == FILTER_USER && e.isSystem) continue;
            if (activeFilter == FILTER_SYSTEM && !e.isSystem) continue;
            if (activeFilter == FILTER_ALL && e.isSystem && !hasRule && !e.launchable) continue;

            if (!searchQuery.isEmpty()) {
                if (!e.label.toLowerCase(Locale.US).contains(searchQuery)
                        && !e.packageName.toLowerCase(Locale.US).contains(searchQuery)) {
                    continue;
                }
            }
            filtered.add(e);
        }

        // Put configured apps on top when browsing All/Games/User, then alphabetical
        Collections.sort(filtered, (a, b) -> {
            boolean aCustom = ruleStore.getRule(a.packageName) != null;
            boolean bCustom = ruleStore.getRule(b.packageName) != null;
            if (aCustom != bCustom) return aCustom ? -1 : 1;
            return a.label.compareToIgnoreCase(b.label);
        });

        adapter.setItems(filtered);
        if (filtered.isEmpty()) {
            tvEmpty.setVisibility(View.VISIBLE);
            tvEmpty.setText(activeFilter == FILTER_CUSTOM
                    ? "No custom rules yet.\nTap any app in \"All\" to pick its refresh rate."
                    : "No matching apps found.");
        } else {
            tvEmpty.setVisibility(View.GONE);
        }
    }

    private void showRatePickerDialog(AppEntry entry) {
        Dialog dlg = new Dialog(this, R.style.SheetDialogTheme);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dlg.setContentView(R.layout.dialog_rate_picker);
        configureSheetWindow(dlg);

        ImageView icon = dlg.findViewById(R.id.dlgAppIcon);
        TextView name = dlg.findViewById(R.id.dlgAppName);
        TextView pkg = dlg.findViewById(R.id.dlgPkgName);
        LinearLayout container = dlg.findViewById(R.id.rateOptionsContainer);
        Switch swBypass = dlg.findViewById(R.id.swForceBypass);
        View bypassRow = dlg.findViewById(R.id.bypassRow);
        TextView gameHint = dlg.findViewById(R.id.tvGameHint);
        Button btnCancel = dlg.findViewById(R.id.btnDlgCancel);
        Button btnSave = dlg.findViewById(R.id.btnDlgSave);

        icon.setImageDrawable(adapter.getCachedIcon(entry.packageName));
        name.setText(entry.label);
        pkg.setText(entry.packageName);
        if (entry.isGame) gameHint.setVisibility(View.VISIBLE);

        RuleStore.AppRule existing = ruleStore.getRule(entry.packageName);
        final int[] selectedHz = {existing != null ? existing.hz : 0};
        final int maxHz = RateCatalog.getMaxRate(this);
        swBypass.setChecked(existing != null ? existing.forceBypass : true);

        // Build selectable rows: 0 (Default) + every supported hardware Hz
        List<Integer> options = new ArrayList<>();
        options.add(0);
        options.addAll(supportedRates);

        final List<TextView> optionViews = new ArrayList<>();
        LinearLayout currentRow = null;
        for (int i = 0; i < options.size(); i++) {
            if (i % 3 == 0) {
                currentRow = new LinearLayout(this);
                currentRow.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) rlp.topMargin = (int) (8 * density);
                currentRow.setLayoutParams(rlp);
                container.addView(currentRow);
            }

            final int hzVal = options.get(i);
            TextView tv = new TextView(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, (int) (46 * density), 1f);
            if (i % 3 != 2) lp.rightMargin = (int) (8 * density);
            tv.setLayoutParams(lp);
            tv.setGravity(Gravity.CENTER);
            tv.setTextSize(13f);
            tv.setTypeface(null, android.graphics.Typeface.BOLD);
            tv.setText(hzVal == 0 ? "Default" : (hzVal + " Hz" + (hzVal == maxHz ? " ★" : "")));
            tv.setTag(hzVal);

            tv.setOnClickListener(v -> {
                selectedHz[0] = hzVal;
                updateRateOptionViews(optionViews, hzVal);
                bypassRow.setAlpha(hzVal == 0 ? 0.45f : 1f);
                swBypass.setEnabled(hzVal != 0);
            });

            optionViews.add(tv);
            currentRow.addView(tv);
        }

        // Fill empty row slots so buttons stay even width
        int rem = options.size() % 3;
        if (rem != 0 && currentRow != null) {
            for (int k = rem; k < 3; k++) {
                View spacer = new View(this);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                        0, (int) (46 * density), 1f);
                if (k != 2) slp.rightMargin = (int) (8 * density);
                spacer.setLayoutParams(slp);
                currentRow.addView(spacer);
            }
        }

        updateRateOptionViews(optionViews, selectedHz[0]);
        bypassRow.setAlpha(selectedHz[0] == 0 ? 0.45f : 1f);
        swBypass.setEnabled(selectedHz[0] != 0);

        btnCancel.setOnClickListener(v -> dlg.dismiss());
        btnSave.setOnClickListener(v -> {
            if (selectedHz[0] <= 0) {
                ruleStore.removeRule(entry.packageName);
                controller.onRuleRemoved(entry.packageName);
                Toast.makeText(this, entry.label + " reset to Default", Toast.LENGTH_SHORT).show();
            } else {
                ruleStore.setRule(entry.packageName, selectedHz[0], swBypass.isChecked());
                Toast.makeText(this,
                        entry.label + " set to " + selectedHz[0] + " Hz"
                                + (swBypass.isChecked() ? " (Force Bypass)" : ""),
                        Toast.LENGTH_SHORT).show();
            }
            dlg.dismiss();
        });

        dlg.show();
    }

    private void updateRateOptionViews(List<TextView> views, int selectedHz) {
        for (TextView tv : views) {
            int hz = (Integer) tv.getTag();
            boolean active = hz == selectedHz;
            GradientDrawable gd = new GradientDrawable();
            gd.setCornerRadius(12 * density);
            if (active) {
                int c = hz == 0 ? getColor(R.color.accent) : RateCatalog.colorForHz(this, hz);
                gd.setColor((c & 0x00FFFFFF) | 0x2A000000);
                gd.setStroke((int) (1.6f * density), c);
                tv.setTextColor(c);
            } else {
                gd.setColor(0xFF0E141F);
                gd.setStroke(Math.max(1, (int) density), getColor(R.color.stroke_subtle));
                tv.setTextColor(getColor(R.color.text_secondary));
            }
            tv.setBackground(gd);
        }
    }

    private int getRestrictedSettingsMode() {
        if (Build.VERSION.SDK_INT < 33) return AppOpsManager.MODE_ALLOWED;
        try {
            AppOpsManager appOps = (AppOpsManager) getSystemService(Context.APP_OPS_SERVICE);
            if (appOps == null) return -1;
            return appOps.unsafeCheckOpNoThrow(
                    "android:access_restricted_settings",
                    Process.myUid(),
                    getPackageName());
        } catch (Throwable t) {
            return -1;
        }
    }

    private void showSetupDialog() {
        Dialog dlg = new Dialog(this, R.style.SheetDialogTheme);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dlg.setContentView(R.layout.dialog_setup);
        configureSheetWindow(dlg);

        TextView tvSvc = dlg.findViewById(R.id.tvSetupServiceState);
        TextView tvRestricted = dlg.findViewById(R.id.tvSetupRestrictedState);
        TextView tvRestrictedAdb = dlg.findViewById(R.id.tvRestrictedAdbCmd);
        TextView tvPerm = dlg.findViewById(R.id.tvSetupPermState);
        TextView tvDiag = dlg.findViewById(R.id.tvDiagnostics);
        TextView tvAdb = dlg.findViewById(R.id.tvAdbCmd);

        Runnable refreshDialog = () -> {
            boolean usageOk = RefreshMonitorService.hasUsageAccess(this);
            boolean svcOk = RefreshMonitorService.isRunning();
            tvSvc.setText(usageOk ? (svcOk ? "ACTIVE" : "GRANTED") : "OFF");
            tvSvc.setTextColor(getColor(usageOk ? R.color.status_ok : R.color.status_warn));

            int rm = getRestrictedSettingsMode();
            if (usageOk || rm == AppOpsManager.MODE_ALLOWED) {
                tvRestricted.setText("ALLOWED");
                tvRestricted.setTextColor(getColor(R.color.status_ok));
            } else if (rm == AppOpsManager.MODE_IGNORED) {
                tvRestricted.setText("BLOCKED · USE ⋮");
                tvRestricted.setTextColor(getColor(R.color.status_warn));
            } else if (rm == AppOpsManager.MODE_ERRORED || rm == AppOpsManager.MODE_DEFAULT) {
                tvRestricted.setText("TAP STEP 1 FIRST");
                tvRestricted.setTextColor(getColor(R.color.status_warn));
            } else {
                tvRestricted.setText("CHECK APP INFO");
                tvRestricted.setTextColor(getColor(R.color.text_secondary));
            }

            boolean secOk = controller.canWriteSecureSettings();
            boolean sysOk = controller.canWriteSystemSettings();
            tvPerm.setText(secOk ? "SECURE OK" : (sysOk ? "SYSTEM ONLY" : "NEEDED"));
            tvPerm.setTextColor(getColor(secOk ? R.color.status_ok : (sysOk ? R.color.accent : R.color.status_warn)));

            tvDiag.setText(buildFullDiagnostics());
        };
        refreshDialog.run();
        activeDialogRefresh = refreshDialog;
        dlg.setOnDismissListener(d -> {
            if (activeDialogRefresh == refreshDialog) {
                activeDialogRefresh = null;
            }
        });

        dlg.findViewById(R.id.btnSetupClose).setOnClickListener(v -> dlg.dismiss());

        dlg.findViewById(R.id.btnOpenUsageAccess).setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
            } catch (Throwable t) {
                Toast.makeText(this, "Could not open Usage Access settings", Toast.LENGTH_SHORT).show();
            }
        });

        dlg.findViewById(R.id.btnOpenAppInfo).setOnClickListener(v -> {
            try {
                Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                i.setData(Uri.fromParts("package", getPackageName(), null));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } catch (Throwable t) {
                Toast.makeText(this, "Could not open App Info", Toast.LENGTH_SHORT).show();
            }
        });

        dlg.findViewById(R.id.btnCopyRestrictedAdb).setOnClickListener(v -> {
            copyToClipboard("HzFlow Unlock Restricted Settings", tvRestrictedAdb.getText().toString());
            Toast.makeText(this, "Unlock ADB command copied", Toast.LENGTH_SHORT).show();
        });

        dlg.findViewById(R.id.btnCopyAdb).setOnClickListener(v -> {
            copyToClipboard("HzFlow ADB Command", tvAdb.getText().toString());
            Toast.makeText(this, "ADB command copied", Toast.LENGTH_SHORT).show();
        });

        dlg.findViewById(R.id.btnWriteSettings).setOnClickListener(v -> {
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS);
                i.setData(Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Throwable t) {
                Toast.makeText(this, "Could not open Write Settings screen", Toast.LENGTH_SHORT).show();
            }
        });

        dlg.findViewById(R.id.btnBatteryOpt).setOnClickListener(v -> {
            try {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
                    Toast.makeText(this, "Already exempted from battery optimization", Toast.LENGTH_SHORT).show();
                    return;
                }
                Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                i.setData(Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Throwable t) {
                Toast.makeText(this, "Open Battery settings manually to allow background", Toast.LENGTH_SHORT).show();
            }
        });

        dlg.findViewById(R.id.btnDisplaySettings).setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_DISPLAY_SETTINGS));
            } catch (Throwable t) {
                Toast.makeText(this, "Could not open Display settings", Toast.LENGTH_SHORT).show();
            }
        });

        dlg.findViewById(R.id.btnReprobe).setOnClickListener(v -> {
            oplusBridge.probe();
            refreshDialog.run();
            refreshStatusDashboard();
            Toast.makeText(this, "Re-probed ColorOS APIs", Toast.LENGTH_SHORT).show();
        });

        dlg.findViewById(R.id.btnCopyReport).setOnClickListener(v -> {
            copyToClipboard("HzFlow Diagnostics", buildFullDiagnostics());
            Toast.makeText(this, "Diagnostic report copied", Toast.LENGTH_SHORT).show();
        });

        dlg.findViewById(R.id.btnRestoreDefaults).setOnClickListener(v -> {
            controller.forceRestoreDefaults();
            refreshDialog.run();
            updateLiveHz();
            Toast.makeText(this, "System refresh rate restored", Toast.LENGTH_SHORT).show();
        });

        dlg.findViewById(R.id.btnClearAll).setOnClickListener(v -> {
            controller.forceRestoreDefaults();
            ruleStore.clearAllRules();
            refreshDialog.run();
            Toast.makeText(this, "All per-app rules cleared", Toast.LENGTH_SHORT).show();
        });

        dlg.show();
    }

    private String buildFullDiagnostics() {
        StringBuilder sb = new StringBuilder();
        sb.append("Device : ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL).append("\n");
        sb.append("Android: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("Display: ").append(Build.DISPLAY).append("\n");
        sb.append("Live Hz: ").append(String.format(Locale.US, "%.2f", RateCatalog.getCurrentRefreshRate(this))).append(" Hz\n");
        sb.append("Modes  :\n").append(RateCatalog.describeModes(this)).append("\n\n");
        sb.append("[Oplus Native Bridge]\n").append(oplusBridge.buildProbeReport()).append("\n\n");
        sb.append("[Settings Keys]\n").append(HzFlowApp.get().getSnapshotStore().describeCurrentSettings()).append("\n\n");
        sb.append("[Last Channel]: ").append(controller.getLastChannel()).append("\n\n");
        sb.append("[Recent Events]\n").append(controller.getLogText());
        return sb.toString();
    }

    private void copyToClipboard(String label, String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
        }
    }

    private void configureSheetWindow(Dialog dlg) {
        Window w = dlg.getWindow();
        if (w == null) return;
        int width = (int) (getResources().getDisplayMetrics().widthPixels - 24 * density);
        w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        w.setGravity(Gravity.CENTER);
        w.getDecorView().setBackgroundColor(Color.TRANSPARENT);
    }
}
