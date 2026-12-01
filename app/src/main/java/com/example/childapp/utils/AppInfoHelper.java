package com.example.childapp.utils;

import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.text.TextUtils;

import androidx.annotation.NonNull;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * ডিভাইসের ইনস্টল করা অ্যাপ ও UsageStatsManager দিয়ে স্ক্রিন টাইম হিসাব করার হেল্পার
 */
public class AppInfoHelper {

    public static String getDeviceName() {
        String manufacturer = Build.MANUFACTURER != null ? Build.MANUFACTURER : "";
        String model = Build.MODEL != null ? Build.MODEL : "Android Device";
        if (model.toLowerCase(Locale.US).startsWith(manufacturer.toLowerCase(Locale.US))) {
            return capitalize(model);
        }
        return capitalize(manufacturer) + " " + model;
    }

    private static String capitalize(String s) {
        if (TextUtils.isEmpty(s)) return "";
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    public static String getAppName(@NonNull Context context, @NonNull String packageName) {
        try {
            PackageManager pm = context.getPackageManager();
            ApplicationInfo info = pm.getApplicationInfo(packageName, 0);
            CharSequence label = pm.getApplicationLabel(info);
            return label != null ? label.toString() : packageName;
        } catch (PackageManager.NameNotFoundException e) {
            return packageName;
        }
    }

    /**
     * ফোনে ইনস্টল থাকা লঞ্চারে দেখানো সব অ্যাপের তালিকা (PackageName -> AppName)
     */
    @NonNull
    public static Map<String, String> getInstalledApps(@NonNull Context context) {
        Map<String, String> appMap = new HashMap<>();
        PackageManager pm = context.getPackageManager();

        Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
        mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);

        List<ResolveInfo> resolveInfos = pm.queryIntentActivities(mainIntent, 0);
        for (ResolveInfo info : resolveInfos) {
            if (info.activityInfo == null) continue;
            String pkg = info.activityInfo.packageName;
            // নিজেদের অ্যাপ বাদ রাখা
            if (pkg.equals(context.getPackageName())) continue;

            CharSequence label = info.loadLabel(pm);
            appMap.put(pkg, label != null ? label.toString() : pkg);
        }
        return appMap;
    }

    /**
     * আজকে রাত ১২টা থেকে এখন পর্যন্ত প্রতিটি অ্যাপের ব্যবহারের সময় (মিনিটে)
     */
    @NonNull
    public static Map<String, Long> getTodayAppUsageMinutes(@NonNull Context context) {
        Map<String, Long> rawMsMap = getTodayRawUsageMs(context);
        Map<String, Long> minutesMap = new HashMap<>();
        for (Map.Entry<String, Long> entry : rawMsMap.entrySet()) {
            long mins = entry.getValue() / 60_000L;
            if (mins > 0) {
                minutesMap.put(entry.getKey(), mins);
            }
        }
        return minutesMap;
    }

    /**
     * আজকের মোট স্ক্রিন টাইম (মিনিটে)
     */
    public static long getTodayTotalUsageMinutes(@NonNull Context context) {
        Map<String, Long> rawMsMap = getTodayRawUsageMs(context);
        long totalMs = 0L;
        for (long ms : rawMsMap.values()) {
            totalMs += ms;
        }
        return totalMs / 60_000L;
    }

    @NonNull
    private static Map<String, Long> getTodayRawUsageMs(@NonNull Context context) {
        Map<String, Long> usageMs = new HashMap<>();
        if (!PermissionHelper.hasUsageStatsPermission(context)) {
            return usageMs;
        }

        UsageStatsManager usm = (UsageStatsManager)
                context.getSystemService(Context.USAGE_STATS_SERVICE);
        if (usm == null) return usageMs;

        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        long startTime = cal.getTimeInMillis();
        long endTime = System.currentTimeMillis();

        UsageEvents events = usm.queryEvents(startTime, endTime);
        if (events == null) return usageMs;

        Map<String, Long> foregroundStart = new HashMap<>();
        UsageEvents.Event event = new UsageEvents.Event();

        while (events.hasNextEvent()) {
            events.getNextEvent(event);
            String pkg = event.getPackageName();
            if (TextUtils.isEmpty(pkg)
                    || pkg.equals(context.getPackageName())
                    || pkg.equals("com.android.systemui")) {
                continue;
            }

            int type = event.getEventType();
            if (type == UsageEvents.Event.ACTIVITY_RESUMED) {
                foregroundStart.put(pkg, event.getTimeStamp());
            } else if (type == UsageEvents.Event.ACTIVITY_PAUSED
                    || type == UsageEvents.Event.ACTIVITY_STOPPED) {
                Long start = foregroundStart.remove(pkg);
                if (start != null && event.getTimeStamp() > start) {
                    long prev = usageMs.containsKey(pkg) ? usageMs.get(pkg) : 0L;
                    usageMs.put(pkg, prev + (event.getTimeStamp() - start));
                }
            }
        }

        // বর্তমানে খোলা থাকা অ্যাপের সময় যোগ করা
        for (Map.Entry<String, Long> entry : foregroundStart.entrySet()) {
            if (endTime > entry.getValue()) {
                String pkg = entry.getKey();
                long prev = usageMs.containsKey(pkg) ? usageMs.get(pkg) : 0L;
                usageMs.put(pkg, prev + (endTime - entry.getValue()));
            }
        }

        return usageMs;
    }

    /**
     * Firebase key-র জন্য ইংরেজি ফরম্যাটে তারিখ (yyyy-MM-dd)
     */
    public static String getTodayDateKey() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
    }
}
