package com.example.childapp.services;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import androidx.annotation.NonNull;

import com.example.childapp.activities.BlockScreenActivity;
import com.example.childapp.utils.AppInfoHelper;
import com.example.childapp.utils.FirebaseHelper;
import com.example.childapp.utils.PrefsHelper;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.ValueEventListener;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * AccessibilityService:
 * ১. Firebase থেকে blockedApps লিস্ট পড়ে অ্যাপ ব্লক করে (List ও Map দুটো ফরম্যাটই সাপোর্ট করে)
 * ২. স্ক্রিন টাইম শিডিউল (sleepStart - sleepEnd) অনুযায়ী সব অ্যাপ ব্লক করে
 * ৩. UsageStatsManager দিয়ে প্রতিদিনের টাইম লিমিট এনফোর্স করে
 * ৪. সঠিক PIN দিলে ৫ মিনিট সাময়িক বাইপাস দেয়
 */
public class AppBlockService extends AccessibilityService {

    private static final String TAG = "AppBlockService";

    public static final String EXTRA_BLOCKED_PACKAGE = "extra_blocked_package";
    public static final String EXTRA_BLOCK_REASON = "extra_block_reason";

    public static final String REASON_APP_BLOCKED = "APP_BLOCKED";
    public static final String REASON_SLEEP_SCHEDULE = "SLEEP_SCHEDULE";
    public static final String REASON_DAILY_LIMIT = "DAILY_LIMIT";

    private static final long BLOCK_COOLDOWN_MS = 1000L;
    private static final long USAGE_CHECK_INTERVAL_MS = 30_000L;

    private PrefsHelper prefsHelper;
    private FirebaseHelper firebaseHelper;
    private ValueEventListener settingsListener;

    private final Set<String> blockedAppsCache = new HashSet<>();
    private final Set<String> essentialWhitelist = new HashSet<>();

    private String lastBlockedPackage = "";
    private long lastBlockLaunchTime = 0L;
    private long lastUsageCheckTime = 0L;

    @Override
    public void onCreate() {
        super.onCreate();
        prefsHelper = new PrefsHelper(this);
        firebaseHelper = new FirebaseHelper(this);
        initEssentialWhitelist();
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        Log.d(TAG, "AppBlockService connected");

        AccessibilityServiceInfo info = getServiceInfo();
        if (info != null) {
            info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    | AccessibilityEvent.TYPE_WINDOWS_CHANGED;
            info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
            info.notificationTimeout = 100;
            setServiceInfo(info);
        }

        prefsHelper.setServiceRunning(true);
        blockedAppsCache.clear();
        blockedAppsCache.addAll(prefsHelper.getBlockedApps());

        firebaseHelper.ensureSignedIn(ok -> {
            if (ok) {
                attachSettingsListener();
            }
        });
    }

    private void initEssentialWhitelist() {
        essentialWhitelist.add(getPackageName());
        essentialWhitelist.add("com.android.systemui");
        essentialWhitelist.add("com.android.dialer");
        essentialWhitelist.add("com.google.android.dialer");
        essentialWhitelist.add("com.samsung.android.dialer");
        essentialWhitelist.add("com.samsung.android.incallui");
        essentialWhitelist.add("com.android.server.telecom");
        essentialWhitelist.add("com.android.phone");
        essentialWhitelist.add("com.google.android.inputmethod.latin");
    }

    private void attachSettingsListener() {
        if (!prefsHelper.isDeviceLinked()) return;
        String deviceId = prefsHelper.getDeviceId();
        if (TextUtils.isEmpty(deviceId)) return;

        if (settingsListener != null) {
            firebaseHelper.removeSettingsListener(deviceId, settingsListener);
        }

        settingsListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                Set<String> newBlocked = new HashSet<>();
                DataSnapshot blockedSnap = snapshot.child("blockedApps");
                if (blockedSnap.exists()) {
                    for (DataSnapshot child : blockedSnap.getChildren()) {
                        // ক্র্যাশ এড়াতে আগে Object হিসেবে পড়া (String List বা Boolean Map দুটোই কাজ করবে)
                        Object val = child.getValue();
                        if (val instanceof String) {
                            String strPkg = ((String) val).trim();
                            if (!TextUtils.isEmpty(strPkg)) {
                                newBlocked.add(strPkg);
                            }
                        } else if (val instanceof Boolean && Boolean.TRUE.equals(val)) {
                            String key = child.getKey();
                            if (!TextUtils.isEmpty(key)) {
                                newBlocked.add(FirebaseHelper.unsanitizePackageKey(key));
                            }
                        }
                    }
                }
                blockedAppsCache.clear();
                blockedAppsCache.addAll(newBlocked);
                prefsHelper.setBlockedApps(newBlocked);

                // dailyLimitMin নিরাপদভাবে পড়া
                Object limitObj = snapshot.child("dailyLimitMin").getValue();
                int limit = (limitObj instanceof Number) ? ((Number) limitObj).intValue() : 0;
                prefsHelper.setDailyLimitMin(limit);

                // sleepStart ও sleepEnd নিরাপদভাবে পড়া
                Object startObj = snapshot.child("sleepStart").getValue();
                Object endObj = snapshot.child("sleepEnd").getValue();
                prefsHelper.setSleepStart(startObj != null ? startObj.toString() : "");
                prefsHelper.setSleepEnd(endObj != null ? endObj.toString() : "");

                // PIN নিরাপদভাবে পড়া
                Object pinObj = snapshot.child("pin").getValue();
                if (pinObj != null && !TextUtils.isEmpty(pinObj.toString())) {
                    prefsHelper.setParentPin(pinObj.toString());
                }

                prefsHelper.setLastSyncTime(System.currentTimeMillis());
                Log.d(TAG, "Settings synced! Blocked apps count: " + newBlocked.size());
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.e(TAG, "Settings sync failed: " + error.getMessage());
            }
        };

        firebaseHelper.listenToSettings(deviceId, settingsListener);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || !prefsHelper.isDeviceLinked()) return;

        if (settingsListener == null) {
            attachSettingsListener();
        }

        String packageName = extractForegroundPackage(event);
        if (TextUtils.isEmpty(packageName) || isEssentialPackage(packageName)) {
            return;
        }

        // ৫ মিনিটের PIN বাইপাস চালু থাকলে ব্লক করবে না
        if (prefsHelper.isPinBypassActive(packageName)) {
            return;
        }

        String blockReason = checkBlockCondition(packageName);
        if (blockReason != null) {
            launchBlockScreen(packageName, blockReason);
        }
    }

    private String extractForegroundPackage(AccessibilityEvent event) {
        if (event.getPackageName() != null) {
            return event.getPackageName().toString();
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null && root.getPackageName() != null) {
            String pkg = root.getPackageName().toString();
            root.recycle();
            return pkg;
        }
        return null;
    }

    private boolean isEssentialPackage(String packageName) {
        if (essentialWhitelist.contains(packageName)) {
            return true;
        }
        if (packageName.equals(getDefaultLauncherPackage())) {
            return true;
        }
        String defaultIme = Settings.Secure.getString(
                getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        if (!TextUtils.isEmpty(defaultIme)) {
            ComponentName imeComponent = ComponentName.unflattenFromString(defaultIme);
            return imeComponent != null && packageName.equals(imeComponent.getPackageName());
        }
        return false;
    }

    private String getDefaultLauncherPackage() {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.addCategory(Intent.CATEGORY_HOME);
        ResolveInfo resolveInfo = getPackageManager()
                .resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
        if (resolveInfo != null && resolveInfo.activityInfo != null) {
            return resolveInfo.activityInfo.packageName;
        }
        return "";
    }

    private String checkBlockCondition(String packageName) {
        if (isWithinSleepSchedule()) {
            return REASON_SLEEP_SCHEDULE;
        }
        if (isDailyLimitExceeded()) {
            return REASON_DAILY_LIMIT;
        }
        Set<String> currentBlocked = blockedAppsCache.isEmpty()
                ? prefsHelper.getBlockedApps()
                : blockedAppsCache;
        if (currentBlocked.contains(packageName)) {
            return REASON_APP_BLOCKED;
        }
        return null;
    }

    private boolean isWithinSleepSchedule() {
        String startStr = prefsHelper.getSleepStart();
        String endStr = prefsHelper.getSleepEnd();
        if (TextUtils.isEmpty(startStr) || TextUtils.isEmpty(endStr)) {
            return false;
        }

        try {
            SimpleDateFormat sdf = new SimpleDateFormat("HH:mm", Locale.US);
            Date startTime = sdf.parse(startStr);
            Date endTime = sdf.parse(endStr);

            Calendar nowCal = Calendar.getInstance();
            String nowStr = String.format(Locale.US, "%02d:%02d",
                    nowCal.get(Calendar.HOUR_OF_DAY), nowCal.get(Calendar.MINUTE));
            Date nowTime = sdf.parse(nowStr);

            if (startTime == null || endTime == null || nowTime == null) return false;

            long startMs = startTime.getTime();
            long endMs = endTime.getTime();
            long nowMs = nowTime.getTime();

            if (startMs < endMs) {
                return nowMs >= startMs && nowMs < endMs;
            } else if (startMs > endMs) {
                return nowMs >= startMs || nowMs < endMs;
            }
        } catch (ParseException e) {
            Log.e(TAG, "Invalid schedule format: " + e.getMessage());
        }
        return false;
    }

    private boolean isDailyLimitExceeded() {
        int limitMin = prefsHelper.getDailyLimitMin();
        if (limitMin <= 0) return false;

        long now = System.currentTimeMillis();
        if (now - lastUsageCheckTime > USAGE_CHECK_INTERVAL_MS) {
            lastUsageCheckTime = now;
            long todayMinutes = AppInfoHelper.getTodayTotalUsageMinutes(this);
            prefsHelper.setTodayScreenTimeMin(todayMinutes);
            prefsHelper.setDailyLimitReached(todayMinutes >= limitMin);
        }
        return prefsHelper.isDailyLimitReached()
                || prefsHelper.getTodayScreenTimeMin() >= limitMin;
    }

    private void launchBlockScreen(String packageName, String reason) {
        long now = System.currentTimeMillis();
        if (packageName.equals(lastBlockedPackage) && (now - lastBlockLaunchTime) < BLOCK_COOLDOWN_MS) {
            return;
        }
        lastBlockedPackage = packageName;
        lastBlockLaunchTime = now;

        Intent intent = new Intent(this, BlockScreenActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        intent.putExtra(EXTRA_BLOCKED_PACKAGE, packageName);
        intent.putExtra(EXTRA_BLOCK_REASON, reason);
        startActivity(intent);
    }

    @Override
    public void onInterrupt() {
        Log.w(TAG, "AppBlockService interrupted");
    }

    @Override
    public boolean onUnbind(Intent intent) {
        handleServiceStopped();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        handleServiceStopped();
        super.onDestroy();
    }

    private void handleServiceStopped() {
        prefsHelper.setServiceRunning(false);
        if (prefsHelper.isDeviceLinked()) {
            String deviceId = prefsHelper.getDeviceId();
            if (settingsListener != null) {
                firebaseHelper.removeSettingsListener(deviceId, settingsListener);
                settingsListener = null;
            }
            firebaseHelper.sendAlert(
                    deviceId,
                    "SERVICE_STOPPED",
                    "শিশুর ফোনে Accessibility প্রটেকশন সার্ভিস বন্ধ করা হয়েছে!"
            );
        }
    }
}