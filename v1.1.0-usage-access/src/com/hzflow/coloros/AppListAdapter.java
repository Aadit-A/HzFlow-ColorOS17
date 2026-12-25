package com.hzflow.coloros;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * High-performance ListView adapter with ViewHolder recycling and async LRU icon loading.
 */
public class AppListAdapter extends BaseAdapter {
    private final Context context;
    private final LayoutInflater inflater;
    private final PackageManager pm;
    private final RuleStore ruleStore;
    private final LruCache<String, Drawable> iconCache;
    private final ExecutorService iconPool = Executors.newFixedThreadPool(2);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<AppEntry> items = new ArrayList<>();
    private final float density;

    public AppListAdapter(Context context, RuleStore ruleStore) {
        this.context = context;
        this.inflater = LayoutInflater.from(context);
        this.pm = context.getPackageManager();
        this.ruleStore = ruleStore;
        this.density = context.getResources().getDisplayMetrics().density;
        this.iconCache = new LruCache<>(120);
    }

    public void setItems(List<AppEntry> next) {
        items.clear();
        if (next != null) items.addAll(next);
        notifyDataSetChanged();
    }

    public Drawable getCachedIcon(String pkg) {
        Drawable cached = iconCache.get(pkg);
        if (cached != null) return cached;
        try {
            Drawable d = pm.getApplicationIcon(pkg);
            iconCache.put(pkg, d);
            return d;
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public int getCount() {
        return items.size();
    }

    @Override
    public AppEntry getItem(int position) {
        return items.get(position);
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        Holder h;
        if (convertView == null) {
            convertView = inflater.inflate(R.layout.item_app, parent, false);
            h = new Holder(convertView);
            convertView.setTag(h);
        } else {
            h = (Holder) convertView.getTag();
        }

        AppEntry entry = items.get(position);
        h.tvName.setText(entry.label);
        h.tvPkg.setText(entry.packageName);

        // Game tag styling
        if (entry.isGame) {
            h.tvGameTag.setVisibility(View.VISIBLE);
            GradientDrawable tagBg = new GradientDrawable();
            tagBg.setColor(0x22818CF8);
            tagBg.setCornerRadius(6 * density);
            tagBg.setStroke(Math.max(1, (int) density), 0x44818CF8);
            h.tvGameTag.setBackground(tagBg);
        } else {
            h.tvGameTag.setVisibility(View.GONE);
        }

        // Hz badge styling
        RuleStore.AppRule rule = ruleStore.getRule(entry.packageName);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setCornerRadius(10 * density);
        if (rule != null && rule.hz > 0) {
            int color = RateCatalog.colorForHz(context, rule.hz);
            badgeBg.setColor((color & 0x00FFFFFF) | 0x22000000);
            badgeBg.setStroke(Math.max(1, (int) density), (color & 0x00FFFFFF) | 0x66000000);
            h.tvHz.setText(rule.hz + " Hz");
            h.tvHz.setTextColor(color);
            h.ivBolt.setVisibility(rule.forceBypass ? View.VISIBLE : View.GONE);
        } else {
            badgeBg.setColor(0xFF182030);
            badgeBg.setStroke(Math.max(1, (int) density), 0xFF253247);
            h.tvHz.setText("Default");
            h.tvHz.setTextColor(context.getColor(R.color.text_muted));
            h.ivBolt.setVisibility(View.GONE);
        }
        h.badgeHz.setBackground(badgeBg);

        // Async icon load with tag guard
        h.boundPkg = entry.packageName;
        Drawable cached = iconCache.get(entry.packageName);
        if (cached != null) {
            h.ivIcon.setImageDrawable(cached);
        } else {
            h.ivIcon.setImageResource(android.R.drawable.sym_def_app_icon);
            final String targetPkg = entry.packageName;
            iconPool.execute(() -> {
                try {
                    Drawable icon = pm.getApplicationIcon(targetPkg);
                    iconCache.put(targetPkg, icon);
                    mainHandler.post(() -> {
                        if (targetPkg.equals(h.boundPkg)) {
                            h.ivIcon.setImageDrawable(icon);
                        }
                    });
                } catch (Throwable ignored) {}
            });
        }

        return convertView;
    }

    public void shutdown() {
        iconPool.shutdownNow();
    }

    private static final class Holder {
        final ImageView ivIcon;
        final TextView tvName;
        final TextView tvGameTag;
        final TextView tvPkg;
        final LinearLayout badgeHz;
        final ImageView ivBolt;
        final TextView tvHz;
        String boundPkg;

        Holder(View v) {
            ivIcon = v.findViewById(R.id.ivAppIcon);
            tvName = v.findViewById(R.id.tvAppName);
            tvGameTag = v.findViewById(R.id.tvGameTag);
            tvPkg = v.findViewById(R.id.tvPkgName);
            badgeHz = v.findViewById(R.id.badgeHz);
            ivBolt = v.findViewById(R.id.ivBolt);
            tvHz = v.findViewById(R.id.tvHzValue);
        }
    }
}
