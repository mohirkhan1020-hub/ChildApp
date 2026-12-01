package com.example.childapp.utils;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import androidx.annotation.NonNull;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * SharedPreferences ম্যানেজার (Phase 1 Pro ফিচারসহ)
 */
public class PrefsHelper {

    private static final String PREF_NAME = "child_guard_prefs";
    public static final String BYPASS_GLOBAL = "*";

    private static final String KEY_ONBOARDING_DONE = "onboarding_done";
    private static final String KEY_DEVICE_ID = "device_id";
    private static final String KEY_BLOCKED_APPS = "blocked_apps";
    private static final String KEY_DAILY_LIMIT_MIN = "daily_limit_min";
    private static final String KEY_DAILY_LIMIT_REACHED = "daily_limit_reached";
    private static final String KEY_TODAY_SCREEN_MIN = "today_screen_min";
    private static final String KEY_SLEEP_START = "sleep_start";
    private static final String KEY_SLEEP_END = "sleep_end";
    private static final String KEY_PARENT_PIN = "parent_pin";
    private static final String KEY_SERVICE_RUNNING = "service_running";
    private static final String KEY_LAST_SYNC_TIME = "last_sync_time";
    private static final String PREFIX_BYPASS = "bypass_expiry_";

    // Phase 1 Pro Keys
    private static final String KEY_PER_APP_LIMITS = "per_app_limits_json";
    private static final String KEY_MULTI_SCHEDULES = "multi_schedules_json";
    private static final String KEY_STUDY_APPS = "study_apps_set";
    private static final String KEY_GUARD_SETTINGS = "guard_settings";
    private static final String KEY_GUARD_PLAYSTORE = "guard_playstore";
    private static final String KEY_AUTO_LOCK_NEW = "auto_lock_new_apps";
    private static final String KEY_BONUS_MIN = "bonus_minutes";
    private static final String KEY_BONUS_DATE = "bonus_date";
    private static final String KEY_WRONG_PIN_COUNT = "wrong_pin_count";

    private final SharedPreferences prefs;

    public PrefsHelper(@NonNull Context context) {
        prefs = context.getApplicationContext()
                .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public boolean isOnboardingDone() { return prefs.getBoolean(KEY_ONBOARDING_DONE, false); }
    public void setOnboardingDone(boolean done) { prefs.edit().putBoolean(KEY_ONBOARDING_DONE, done).apply(); }

    public String getDeviceId() { return prefs.getString(KEY_DEVICE_ID, ""); }
    public void setDeviceId(String deviceId) { prefs.edit().putString(KEY_DEVICE_ID, deviceId).apply(); }
    public boolean isDeviceLinked() { return !TextUtils.isEmpty(getDeviceId()); }

    @NonNull
    public Set<String> getBlockedApps() {
        Set<String> saved = prefs.getStringSet(KEY_BLOCKED_APPS, null);
        return saved != null ? new HashSet<>(saved) : new HashSet<>();
    }
    public void setBlockedApps(@NonNull Set<String> apps) {
        prefs.edit().putStringSet(KEY_BLOCKED_APPS, new HashSet<>(apps)).apply();
    }

    public int getDailyLimitMin() { return prefs.getInt(KEY_DAILY_LIMIT_MIN, 0); }
    public void setDailyLimitMin(int minutes) { prefs.edit().putInt(KEY_DAILY_LIMIT_MIN, minutes).apply(); }

    public boolean isDailyLimitReached() { return prefs.getBoolean(KEY_DAILY_LIMIT_REACHED, false); }
    public void setDailyLimitReached(boolean reached) { prefs.edit().putBoolean(KEY_DAILY_LIMIT_REACHED, reached).apply(); }

    public long getTodayScreenTimeMin() { return prefs.getLong(KEY_TODAY_SCREEN_MIN, 0L); }
    public void setTodayScreenTimeMin(long minutes) { prefs.edit().putLong(KEY_TODAY_SCREEN_MIN, minutes).apply(); }

    public String getSleepStart() { return prefs.getString(KEY_SLEEP_START, ""); }
    public void setSleepStart(String sleepStart) { prefs.edit().putString(KEY_SLEEP_START, sleepStart).apply(); }

    public String getSleepEnd() { return prefs.getString(KEY_SLEEP_END, ""); }
    public void setSleepEnd(String sleepEnd) { prefs.edit().putString(KEY_SLEEP_END, sleepEnd).apply(); }

    public String getParentPin() { return prefs.getString(KEY_PARENT_PIN, "1234"); }
    public void setParentPin(String pin) { prefs.edit().putString(KEY_PARENT_PIN, pin).apply(); }

    public void grantPinBypass(String packageOrGlobal, long durationMs) {
        String target = TextUtils.isEmpty(packageOrGlobal) ? BYPASS_GLOBAL : packageOrGlobal;
        long expiry = System.currentTimeMillis() + durationMs;
        prefs.edit().putLong(PREFIX_BYPASS + target, expiry).apply();
    }

    public boolean isPinBypassActive(String packageName) {
        long now = System.currentTimeMillis();
        if (now < prefs.getLong(PREFIX_BYPASS + BYPASS_GLOBAL, 0L)) {
            return true;
        }
        if (!TextUtils.isEmpty(packageName)) {
            return now < prefs.getLong(PREFIX_BYPASS + packageName, 0L);
        }
        return false;
    }

    public boolean isServiceRunning() { return prefs.getBoolean(KEY_SERVICE_RUNNING, false); }
    public void setServiceRunning(boolean running) { prefs.edit().putBoolean(KEY_SERVICE_RUNNING, running).apply(); }

    public long getLastSyncTime() { return prefs.getLong(KEY_LAST_SYNC_TIME, 0L); }
    public void setLastSyncTime(long timeMs) { prefs.edit().putLong(KEY_LAST_SYNC_TIME, timeMs).apply(); }

    // ==================== PHASE 1 PRO HELPERS ====================

    public void setPerAppLimits(@NonNull Map<String, Integer> limits) {
        JSONObject obj = new JSONObject();
        try {
            for (Map.Entry<String, Integer> e : limits.entrySet()) {
                obj.put(e.getKey(), e.getValue());
            }
        } catch (Exception ignored) {}
        prefs.edit().putString(KEY_PER_APP_LIMITS, obj.toString()).apply();
    }

    @NonNull
    public Map<String, Integer> getPerAppLimits() {
        Map<String, Integer> map = new HashMap<>();
        String json = prefs.getString(KEY_PER_APP_LIMITS, "{}");
        try {
            JSONObject obj = new JSONObject(json);
            Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                map.put(k, obj.optInt(k, 0));
            }
        } catch (Exception ignored) {}
        return map;
    }

    // Format each entry: "start|end|daysCsv" e.g. "08:00|14:00|MON,TUE,WED"
    public void setMultiSchedules(@NonNull List<String> schedules) {
        JSONArray arr = new JSONArray();
        for (String s : schedules) arr.put(s);
        prefs.edit().putString(KEY_MULTI_SCHEDULES, arr.toString()).apply();
    }

    @NonNull
    public List<String> getMultiSchedules() {
        List<String> list = new ArrayList<>();
        String json = prefs.getString(KEY_MULTI_SCHEDULES, "[]");
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                list.add(arr.getString(i));
            }
        } catch (Exception ignored) {}
        return list;
    }

    @NonNull
    public Set<String> getStudyApps() {
        Set<String> saved = prefs.getStringSet(KEY_STUDY_APPS, null);
        return saved != null ? new HashSet<>(saved) : new HashSet<>();
    }
    public void setStudyApps(@NonNull Set<String> apps) {
        prefs.edit().putStringSet(KEY_STUDY_APPS, new HashSet<>(apps)).apply();
    }

    public boolean isGuardSettingsEnabled() { return prefs.getBoolean(KEY_GUARD_SETTINGS, true); }
    public void setGuardSettingsEnabled(boolean enabled) { prefs.edit().putBoolean(KEY_GUARD_SETTINGS, enabled).apply(); }

    public boolean isGuardPlayStoreEnabled() { return prefs.getBoolean(KEY_GUARD_PLAYSTORE, false); }
    public void setGuardPlayStoreEnabled(boolean enabled) { prefs.edit().putBoolean(KEY_GUARD_PLAYSTORE, enabled).apply(); }

    public boolean isAutoLockNewApps() { return prefs.getBoolean(KEY_AUTO_LOCK_NEW, false); }
    public void setAutoLockNewApps(boolean enabled) { prefs.edit().putBoolean(KEY_AUTO_LOCK_NEW, enabled).apply(); }

    // আজকের Study-to-Earn বোনাস ও Approve হওয়া +15 min বোনাস
    public void setTodayBonusMin(String todayDate, int bonusMin) {
        prefs.edit().putString(KEY_BONUS_DATE, todayDate).putInt(KEY_BONUS_MIN, bonusMin).apply();
    }

    public int getTodayBonusMin(String todayDate) {
        if (!todayDate.equals(prefs.getString(KEY_BONUS_DATE, ""))) {
            return 0;
        }
        return prefs.getInt(KEY_BONUS_MIN, 0);
    }

    public void addApprovedBonusMin(String todayDate, int addMin) {
        int current = getTodayBonusMin(todayDate);
        setTodayBonusMin(todayDate, current + addMin);
    }

    public int incrementWrongPinCount() {
        int c = prefs.getInt(KEY_WRONG_PIN_COUNT, 0) + 1;
        prefs.edit().putInt(KEY_WRONG_PIN_COUNT, c).apply();
        return c;
    }

    public void resetWrongPinCount() {
        prefs.edit().putInt(KEY_WRONG_PIN_COUNT, 0).apply();
    }
}
// PrefsHelper.java এর ভেতরে যুক্ত করুন:

public static boolean isBlockAdultSitesEnabled(Context context) {
    SharedPreferences prefs = context.getSharedPreferences("child_prefs", Context.MODE_PRIVATE);
    return prefs.getBoolean("block_adult_sites", true);
}

public static List<String> getBlockedDomains(Context context) {
    SharedPreferences prefs = context.getSharedPreferences("child_prefs", Context.MODE_PRIVATE);
    String raw = prefs.getString("blocked_domains_list", "");
    List<String> list = new ArrayList<>();
    if (!raw.isEmpty()) {
        String[] parts = raw.split(",");
        for (String p : parts) {
            if (!p.trim().isEmpty()) {
                list.add(p.trim().replace("_", "."));
            }
        }
    }
    return list;
}