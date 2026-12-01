package com.example.childapp.services;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.animation.ObjectAnimator;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.example.childapp.R;
import com.example.childapp.activities.BlockScreenActivity;
import com.example.childapp.utils.AppInfoHelper;
import com.example.childapp.utils.FirebaseHelper;
import com.example.childapp.utils.PrefsHelper;
import com.google.android.material.button.MaterialButton;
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
 * AccessibilityService (Android 7 - Android 16 / MagicOS 10 compatible):
 * ১. ব্লক করা অ্যাপ খুললেই performGlobalAction(GLOBAL_ACTION_HOME) দিয়ে বন্ধ করে
 * ২. Android 15/16 BAL ব্লক এড়াতে সরাসরি TYPE_ACCESSIBILITY_OVERLAY দিয়ে ব্লক ও PIN স্ক্রিন দেখায়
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
    private WindowManager windowManager;

    private final Set<String> blockedAppsCache = new HashSet<>();
    private final Set<String> essentialWhitelist = new HashSet<>();

    private String lastBlockedPackage = "";
    private long lastBlockLaunchTime = 0L;
    private long lastUsageCheckTime = 0L;

    private View overlayView = null;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override
    public void onCreate() {
        super.onCreate();
        prefsHelper = new PrefsHelper(this);
        firebaseHelper = new FirebaseHelper(this);
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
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

                Object limitObj = snapshot.child("dailyLimitMin").getValue();
                int limit = (limitObj instanceof Number) ? ((Number) limitObj).intValue() : 0;
                prefsHelper.setDailyLimitMin(limit);

                Object startObj = snapshot.child("sleepStart").getValue();
                Object endObj = snapshot.child("sleepEnd").getValue();
                prefsHelper.setSleepStart(startObj != null ? startObj.toString() : "");
                prefsHelper.setSleepEnd(endObj != null ? endObj.toString() : "");

                Object pinObj = snapshot.child("pin").getValue();
                if (pinObj != null && !TextUtils.isEmpty(pinObj.toString())) {
                    prefsHelper.setParentPin(pinObj.toString());
                }

                prefsHelper.setLastSyncTime(System.currentTimeMillis());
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

        if (prefsHelper.isPinBypassActive(packageName)) {
            return;
        }

        String blockReason = checkBlockCondition(packageName);
        if (blockReason != null) {
            blockAppNow(packageName, blockReason);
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

    /**
     * ১. প্রথমে GLOBAL_ACTION_HOME দিয়ে ব্লক করা অ্যাপ সাথে সাথে বন্ধ করে
     * ২. এরপর TYPE_ACCESSIBILITY_OVERLAY দিয়ে ব্লক ও PIN স্ক্রিন দেখায়
     */
    private void blockAppNow(String packageName, String reason) {
        long now = System.currentTimeMillis();
        if (packageName.equals(lastBlockedPackage) && (now - lastBlockLaunchTime) < BLOCK_COOLDOWN_MS) {
            return;
        }
        lastBlockedPackage = packageName;
        lastBlockLaunchTime = now;

        // ব্লক করা অ্যাপ থেকে সাথে সাথে বের করে দেওয়া (Android 16-তেও শতভাগ কাজ করে)
        performGlobalAction(GLOBAL_ACTION_HOME);

        mainHandler.post(() -> showBlockOverlay(packageName, reason));
    }

    private void showBlockOverlay(String packageName, String reason) {
        removeBlockOverlay();
        if (windowManager == null) return;

        try {
            Context themedContext = new ContextThemeWrapper(this, R.style.Theme_ChildApp);
            overlayView = LayoutInflater.from(themedContext)
                    .inflate(R.layout.activity_block_screen, null);

            TextView tvTitle = overlayView.findViewById(R.id.tvBlockTitle);
            TextView tvSubtitle = overlayView.findViewById(R.id.tvBlockSubtitle);
            TextView tvPinError = overlayView.findViewById(R.id.tvPinError);
            LinearLayout pinDotsContainer = overlayView.findViewById(R.id.pinDotsContainer);

            View[] pinDots = new View[]{
                    overlayView.findViewById(R.id.dot1),
                    overlayView.findViewById(R.id.dot2),
                    overlayView.findViewById(R.id.dot3),
                    overlayView.findViewById(R.id.dot4)
            };

            String appName = AppInfoHelper.getAppName(this, packageName);
            if (REASON_SLEEP_SCHEDULE.equals(reason)) {
                tvTitle.setText(R.string.block_title_sleep);
                tvSubtitle.setText(R.string.block_desc_sleep);
            } else if (REASON_DAILY_LIMIT.equals(reason)) {
                tvTitle.setText(R.string.block_title_limit);
                tvSubtitle.setText(R.string.block_desc_limit);
            } else {
                tvTitle.setText(R.string.block_title_app);
                tvSubtitle.setText(TextUtils.isEmpty(appName)
                        ? getString(R.string.block_desc_app_generic)
                        : getString(R.string.block_desc_app_named, appName));
            }

            final StringBuilder enteredPin = new StringBuilder();

            int[] keyIds = {
                    R.id.btnKey0, R.id.btnKey1, R.id.btnKey2, R.id.btnKey3, R.id.btnKey4,
                    R.id.btnKey5, R.id.btnKey6, R.id.btnKey7, R.id.btnKey8, R.id.btnKey9
            };

            Runnable refreshDots = () -> {
                int len = enteredPin.length();
                for (int i = 0; i < 4; i++) {
                    pinDots[i].setBackgroundResource(
                            i < len ? R.drawable.bg_pin_dot_filled : R.drawable.bg_pin_dot_empty);
                }
            };

            for (int i = 0; i < keyIds.length; i++) {
                final String digit = String.valueOf(i);
                MaterialButton btn = overlayView.findViewById(keyIds[i]);
                btn.setOnClickListener(v -> {
                    if (enteredPin.length() >= 4) return;
                    tvPinError.setVisibility(View.INVISIBLE);
                    enteredPin.append(digit);
                    refreshDots.run();

                    if (enteredPin.length() == 4) {
                        if (enteredPin.toString().equals(prefsHelper.getParentPin())) {
                            String target = REASON_APP_BLOCKED.equals(reason)
                                    ? packageName : PrefsHelper.BYPASS_GLOBAL;
                            prefsHelper.grantPinBypass(target, 5 * 60 * 1000L);
                            Toast.makeText(this, R.string.msg_pin_bypass_granted, Toast.LENGTH_SHORT).show();
                            removeBlockOverlay();
                        } else {
                            tvPinError.setVisibility(View.VISIBLE);
                            ObjectAnimator.ofFloat(pinDotsContainer, "translationX",
                                    0f, 25f, -25f, 25f, -25f, 15f, -15f, 6f, -6f, 0f)
                                    .setDuration(450).start();
                            mainHandler.postDelayed(() -> {
                                enteredPin.setLength(0);
                                refreshDots.run();
                            }, 350);
                        }
                    }
                });
            }

            MaterialButton btnBackspace = overlayView.findViewById(R.id.btnKeyBackspace);
            btnBackspace.setOnClickListener(v -> {
                if (enteredPin.length() > 0) {
                    enteredPin.deleteCharAt(enteredPin.length() - 1);
                    refreshDots.run();
                }
            });

            // ব্যাক বাটন চাপলে ওভারলে সরে হোম স্ক্রিনে থাকবে (ব্লক করা অ্যাপে ফিরবে না)
            overlayView.setFocusableInTouchMode(true);
            overlayView.requestFocus();
            overlayView.setOnKeyListener((v, keyCode, event) -> {
                if (keyCode == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP) {
                    removeBlockOverlay();
                    return true;
                }
                return false;
            });

            int layoutType = Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1
                    ? WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;

            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    layoutType,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_FULLSCREEN,
                    PixelFormat.TRANSLUCENT
            );
            params.gravity = Gravity.CENTER;

            windowManager.addView(overlayView, params);
        } catch (Exception e) {
            Log.e(TAG, "Overlay failed, fallback to Activity: " + e.getMessage());
            removeBlockOverlay();
            Intent intent = new Intent(this, BlockScreenActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            intent.putExtra(EXTRA_BLOCKED_PACKAGE, packageName);
            intent.putExtra(EXTRA_BLOCK_REASON, reason);
            startActivity(intent);
        }
    }

    private void removeBlockOverlay() {
        if (overlayView != null && windowManager != null) {
            try {
                windowManager.removeViewImmediate(overlayView);
            } catch (Exception ignored) {
            }
            overlayView = null;
        }
    }

    @Override
    public void onInterrupt() {
        removeBlockOverlay();
    }

    @Override
    public boolean onUnbind(Intent intent) {
        removeBlockOverlay();
        handleServiceStopped();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        removeBlockOverlay();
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