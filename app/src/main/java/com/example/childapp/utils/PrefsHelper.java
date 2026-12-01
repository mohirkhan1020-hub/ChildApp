package com.example.childapp.utils;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import androidx.annotation.NonNull;

import java.util.HashSet;
import java.util.Set;

/**
 * SharedPreferences ম্যানেজার:
 * ডিভাইস আইডি, ব্লকলিস্ট, শিডিউল, PIN এবং ৫-মিনিটের বাইপাস টাইম লোকালি সংরক্ষণ করে।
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

    private final SharedPreferences prefs;

    public PrefsHelper(@NonNull Context context) {
        prefs = context.getApplicationContext()
                .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public boolean isOnboardingDone() {
        return prefs.getBoolean(KEY_ONBOARDING_DONE, false);
    }

    public void setOnboardingDone(boolean done) {
        prefs.edit().putBoolean(KEY_ONBOARDING_DONE, done).apply();
    }

    public String getDeviceId() {
        return prefs.getString(KEY_DEVICE_ID, "");
    }

    public void setDeviceId(String deviceId) {
        prefs.edit().putString(KEY_DEVICE_ID, deviceId).apply();
    }

    public boolean isDeviceLinked() {
        return !TextUtils.isEmpty(getDeviceId());
    }

    @NonNull
    public Set<String> getBlockedApps() {
        Set<String> saved = prefs.getStringSet(KEY_BLOCKED_APPS, null);
        return saved != null ? new HashSet<>(saved) : new HashSet<>();
    }

    public void setBlockedApps(@NonNull Set<String> apps) {
        prefs.edit().putStringSet(KEY_BLOCKED_APPS, new HashSet<>(apps)).apply();
    }

    public int getDailyLimitMin() {
        return prefs.getInt(KEY_DAILY_LIMIT_MIN, 0);
    }

    public void setDailyLimitMin(int minutes) {
        prefs.edit().putInt(KEY_DAILY_LIMIT_MIN, minutes).apply();
    }

    public boolean isDailyLimitReached() {
        return prefs.getBoolean(KEY_DAILY_LIMIT_REACHED, false);
    }

    public void setDailyLimitReached(boolean reached) {
        prefs.edit().putBoolean(KEY_DAILY_LIMIT_REACHED, reached).apply();
    }

    public long getTodayScreenTimeMin() {
        return prefs.getLong(KEY_TODAY_SCREEN_MIN, 0L);
    }

    public void setTodayScreenTimeMin(long minutes) {
        prefs.edit().putLong(KEY_TODAY_SCREEN_MIN, minutes).apply();
    }

    public String getSleepStart() {
        return prefs.getString(KEY_SLEEP_START, "");
    }

    public void setSleepStart(String sleepStart) {
        prefs.edit().putString(KEY_SLEEP_START, sleepStart).apply();
    }

    public String getSleepEnd() {
        return prefs.getString(KEY_SLEEP_END, "");
    }

    public void setSleepEnd(String sleepEnd) {
        prefs.edit().putString(KEY_SLEEP_END, sleepEnd).apply();
    }

    public String getParentPin() {
        // Firebase থেকে না আসা পর্যন্ত ডিফল্ট পিন 1234
        return prefs.getString(KEY_PARENT_PIN, "1234");
    }

    public void setParentPin(String pin) {
        prefs.edit().putString(KEY_PARENT_PIN, pin).apply();
    }

    /**
     * পিন ভেরিফাই সফল হলে নির্দিষ্ট প্যাকেজ বা গ্লোবাল বাইপাস দেওয়া (যেমন ৫ মিনিট)
     */
    public void grantPinBypass(String packageOrGlobal, long durationMs) {
        String target = TextUtils.isEmpty(packageOrGlobal) ? BYPASS_GLOBAL : packageOrGlobal;
        long expiry = System.currentTimeMillis() + durationMs;
        prefs.edit().putLong(PREFIX_BYPASS + target, expiry).apply();
    }

    public boolean isPinBypassActive(String packageName) {
        long now = System.currentTimeMillis();
        long globalExpiry = prefs.getLong(PREFIX_BYPASS + BYPASS_GLOBAL, 0L);
        if (now < globalExpiry) {
            return true;
        }
        if (!TextUtils.isEmpty(packageName)) {
            long pkgExpiry = prefs.getLong(PREFIX_BYPASS + packageName, 0L);
            return now < pkgExpiry;
        }
        return false;
    }

    public boolean isServiceRunning() {
        return prefs.getBoolean(KEY_SERVICE_RUNNING, false);
    }

    public void setServiceRunning(boolean running) {
        prefs.edit().putBoolean(KEY_SERVICE_RUNNING, running).apply();
    }

    public long getLastSyncTime() {
        return prefs.getLong(KEY_LAST_SYNC_TIME, 0L);
    }

    public void setLastSyncTime(long timeMs) {
        prefs.edit().putLong(KEY_LAST_SYNC_TIME, timeMs).apply();
    }
}
