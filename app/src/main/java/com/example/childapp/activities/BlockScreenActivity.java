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
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * AppBlockService (Pro Phase 1 - Android 7 to 16 compatible):
 * - App Blocklist, Per-App Limit, Multi-Slot Weekly Schedule, Study-to-Earn Bonus
 * - Settings / Uninstall / Play Store Anti-Tamper Guard
 * - "+15 Min" Unlock Request real-time approval listener
 * - [NEW] Real-time Web Browser URL Filtering & Safety Guard
 * - [NEW] Outgoing Chat (User typed message) capture engine
 */
public class AppBlockService extends AccessibilityService {

    private static final String TAG = "AppBlockService";

    public static final String EXTRA_BLOCKED_PACKAGE = "extra_blocked_package";
    public static final String EXTRA_BLOCK_REASON = "extra_block_reason";

    public static final String REASON_APP_BLOCKED = "APP_BLOCKED";
    public static final String REASON_SLEEP_SCHEDULE = "SLEEP_SCHEDULE";
    public static final String REASON_DAILY_LIMIT = "DAILY_LIMIT";
    public static final String REASON_APP_TIME_LIMIT = "APP_TIME_LIMIT";
    public static final String REASON_TAMPER_GUARD = "TAMPER_GUARD";
    public static final String REASON_WEB_BLOCKED = "WEB_BLOCKED";

    private static final long BLOCK_COOLDOWN_MS = 1000L;
    private static final long USAGE_CHECK_INTERVAL_MS = 30_000L;

    private PrefsHelper prefsHelper;
    private FirebaseHelper firebaseHelper;
    private ValueEventListener settingsListener;
    private ValueEventListener requestListener;
    private WindowManager windowManager;

    private final Set<String> blockedAppsCache = new HashSet<>();
    private final Set<String> studyAppsCache = new HashSet<>();
    private final Map<String, Integer> perAppLimitsCache = new HashMap<>();
    private final List<String> multiSchedulesCache = new ArrayList<>();
    private final Map<String, Long> appUsageCache = new HashMap<>();
    private final Set<String> essentialWhitelist = new HashSet<>();

    // Web & Chat Safety Caches
    private final Set<String> blockedDomainsCache = new HashSet<>();
    private boolean blockAdultSites = true;
    private String lastCapturedTypedText = "";
    private long lastTypedTime = 0L;
    private String lastBlockedUrl = "";

    private String lastBlockedPackage = "";
    private long lastBlockLaunchTime = 0L;
    private long lastUsageCheckTime = 0L;
    private long lastTamperAlertTime = 0L;
    private int dynamicStudyBonusMin = 0;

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
        AccessibilityServiceInfo info = getServiceInfo();
        if (info != null) {
            // উইন্ডো স্টেট, টেক্সট পরিবর্তন ও বাটন ক্লিক শোনার ইভেন্ট ফ্ল্যাগ
            info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    | AccessibilityEvent.TYPE_WINDOWS_CHANGED
                    | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                    | AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
                    | AccessibilityEvent.TYPE_VIEW_CLICKED;
            info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
            info.notificationTimeout = 120;
            setServiceInfo(info);
        }

        prefsHelper.setServiceRunning(true);
        loadCachesFromPrefs();

        firebaseHelper.ensureSignedIn(ok -> {
            if (ok) {
                attachSettingsListener();
                attachRequestListener();
            }
        });
    }

    private void loadCachesFromPrefs() {
        blockedAppsCache.clear();
        blockedAppsCache.addAll(prefsHelper.getBlockedApps());
        studyAppsCache.clear();
        studyAppsCache.addAll(prefsHelper.getStudyApps());
        perAppLimitsCache.clear();
        perAppLimitsCache.putAll(prefsHelper.getPerAppLimits());
        multiSchedulesCache.clear();
        multiSchedulesCache.addAll(prefsHelper.getMultiSchedules());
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
                // ১. Blocked Apps
                Set<String> newBlocked = parsePackageSet(snapshot.child("blockedApps"));
                blockedAppsCache.clear();
                blockedAppsCache.addAll(newBlocked);
                prefsHelper.setBlockedApps(newBlocked);

                // ২. Study Apps (Study-to-Earn Bonus)
                Set<String> newStudy = parsePackageSet(snapshot.child("studyApps"));
                studyAppsCache.clear();
                studyAppsCache.addAll(newStudy);
                prefsHelper.setStudyApps(newStudy);

                // ৩. Per-App Limits
                Map<String, Integer> newLimits = new HashMap<>();
                DataSnapshot limitsSnap = snapshot.child("perAppLimits");
                for (DataSnapshot c : limitsSnap.getChildren()) {
                    if (c.getKey() != null && c.getValue() instanceof Number) {
                        int min = ((Number) c.getValue()).intValue();
                        if (min > 0) {
                            newLimits.put(FirebaseHelper.unsanitizePackageKey(c.getKey()), min);
                        }
                    }
                }
                perAppLimitsCache.clear();
                perAppLimitsCache.putAll(newLimits);
                prefsHelper.setPerAppLimits(newLimits);

                // ৪. Multi-Slot Weekly Schedules
                List<String> newSchedules = new ArrayList<>();
                DataSnapshot schedSnap = snapshot.child("schedules");
                for (DataSnapshot c : schedSnap.getChildren()) {
                    Object start = c.child("start").getValue();
                    Object end = c.child("end").getValue();
                    Object days = c.child("days").getValue();
                    if (start != null && end != null) {
                        String daysStr = days != null ? days.toString() : "ALL";
                        newSchedules.add(start.toString() + "|" + end.toString() + "|" + daysStr);
                    }
                }
                multiSchedulesCache.clear();
                multiSchedulesCache.addAll(newSchedules);
                prefsHelper.setMultiSchedules(newSchedules);

                // ৫. Anti-Tamper Flags
                DataSnapshot tamperSnap = snapshot.child("antiTamper");
                if (tamperSnap.exists()) {
                    Boolean gs = tamperSnap.child("guardSettings").getValue(Boolean.class);
                    Boolean gp = tamperSnap.child("guardPlayStore").getValue(Boolean.class);
                    Boolean al = tamperSnap.child("autoLockNewApps").getValue(Boolean.class);
                    if (gs != null) prefsHelper.setGuardSettingsEnabled(gs);
                    if (gp != null) prefsHelper.setGuardPlayStoreEnabled(gp);
                    if (al != null) prefsHelper.setAutoLockNewApps(al);
                }

                // ৬. Web Safety সেটিংস সিঙ্ক
                DataSnapshot webSnap = snapshot.child("webSafety");
                if (webSnap.exists()) {
                    Boolean adult = webSnap.child("blockAdultSites").getValue(Boolean.class);
                    blockAdultSites = (adult != null) ? adult : true;

                    blockedDomainsCache.clear();
                    DataSnapshot domainsSnap = webSnap.child("blockedDomains");
                    for (DataSnapshot d : domainsSnap.getChildren()) {
                        Object dVal = d.getValue();
                        if (dVal instanceof String) {
                            blockedDomainsCache.add(((String) dVal).toLowerCase(Locale.ROOT));
                        }
                    }
                }

                // ৭. Global Daily Limit, Sleep Schedule & PIN
                Object limitObj = snapshot.child("dailyLimitMin").getValue();
                prefsHelper.setDailyLimitMin(limitObj instanceof Number ? ((Number) limitObj).intValue() : 0);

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
                Log.e(TAG, "Settings sync error: " + error.getMessage());
            }
        };

        firebaseHelper.listenToSettings(deviceId, settingsListener);
    }

    private void attachRequestListener() {
        if (!prefsHelper.isDeviceLinked()) return;
        String deviceId = prefsHelper.getDeviceId();
        if (TextUtils.isEmpty(deviceId)) return;

        if (requestListener != null) {
            firebaseHelper.removeTimeRequestsListener(deviceId, requestListener);
        }

        requestListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                String today = AppInfoHelper.getTodayDateKey();
                for (DataSnapshot req : snapshot.getChildren()) {
                    String status = req.child("status").getValue(String.class);
                    if ("APPROVED".equals(status) && req.getKey() != null) {
                        String pkg = req.child("packageName").getValue(String.class);
                        String reason = req.child("reason").getValue(String.class);
                        Object minsObj = req.child("minutes").getValue();
                        int mins = minsObj instanceof Number ? ((Number) minsObj).intValue() : 15;

                        if (REASON_DAILY_LIMIT.equals(reason) || REASON_SLEEP_SCHEDULE.equals(reason)) {
                            prefsHelper.grantPinBypass(PrefsHelper.BYPASS_GLOBAL, mins * 60_000L);
                            prefsHelper.addApprovedBonusMin(today, mins);
                        } else if (!TextUtils.isEmpty(pkg)) {
                            prefsHelper.grantPinBypass(pkg, mins * 60_000L);
                        } else {
                            prefsHelper.grantPinBypass(PrefsHelper.BYPASS_GLOBAL, mins * 60_000L);
                        }

                        firebaseHelper.markRequestConsumed(deviceId, req.getKey());
                        mainHandler.post(() -> {
                            removeBlockOverlay();
                            Toast.makeText(AppBlockService.this,
                                    "প্যারেন্ট +" + mins + " মিনিট সময় অনুমোদন করেছেন!",
                                    Toast.LENGTH_LONG).show();
                        });
                    }
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {}
        };

        firebaseHelper.listenToTimeRequests(deviceId, requestListener);
    }

    private Set<String> parsePackageSet(DataSnapshot snap) {
        Set<String> set = new HashSet<>();
        if (snap == null || !snap.exists()) return set;
        for (DataSnapshot child : snap.getChildren()) {
            Object val = child.getValue();
            if (val instanceof String) {
                String s = ((String) val).trim();
                if (!TextUtils.isEmpty(s)) set.add(s);
            } else if (val instanceof Boolean && Boolean.TRUE.equals(val) && child.getKey() != null) {
                set.add(FirebaseHelper.unsanitizePackageKey(child.getKey()));
            }
        }
        return set;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || !prefsHelper.isDeviceLinked()) return;

        if (settingsListener == null) attachSettingsListener();
        if (requestListener == null) attachRequestListener();

        int eventType = event.getEventType();
        String packageName = extractForegroundPackage(event);
        if (TextUtils.isEmpty(packageName) || isEssentialPackage(packageName)) {
            return;
        }

        // -------------------------------------------------------------
        // ১. আউটগোয়িং চ্যাট ক্যাপচার (বাচ্চা চ্যাটে কী টাইপ করে পাঠাচ্ছে)
        // -------------------------------------------------------------
        if (isMessagingApp(packageName)) {
            handleOutgoingChatCapture(event, packageName);
            // টাইপিং বা ক্লিকে অ্যাপ ব্লক চেকের দরকার নেই, পারফরম্যান্স বাঁচানোর জন্য রিটার্ন
            if (eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED || eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
                return;
            }
        }

        // -------------------------------------------------------------
        // ২. ওয়েব সেফটি ও রিয়েল-টাইম ব্রাউজার ফিল্টারিং
        // -------------------------------------------------------------
        if (isBrowserApp(packageName)) {
            if (checkAndFilterBrowserUrl(packageName)) {
                return; // ক্ষতিকর সাইট পেয়ে ব্লক স্ক্রিন শো করা হয়েছে
            }
        }

        if (prefsHelper.isPinBypassActive(packageName)) {
            return;
        }

        // ৩. Anti-Tamper গার্ড চেক (Settings, Uninstall, Play Store)
        if (isTamperScreen(packageName)) {
            long now = System.currentTimeMillis();
            if (now - lastTamperAlertTime > 10_000L) {
                lastTamperAlertTime = now;
                firebaseHelper.logTamperAudit(prefsHelper.getDeviceId(),
                        "TAMPER_SETTINGS_ACCESS",
                        "শিশু সুরক্ষিত সেটিংস বা প্লে স্টোর খোলার চেষ্টা করেছে (" + packageName + ")।");
            }
            blockAppNow(packageName, REASON_TAMPER_GUARD);
            return;
        }

        // Content-changed ইভেন্ট শুধু Tamper স্ক্রিন ধরার জন্য, সাধারণ অ্যাপ ব্লকিং WindowStateChanged-এ
        if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            return;
        }

        String blockReason = checkBlockCondition(packageName);
        if (blockReason != null) {
            blockAppNow(packageName, blockReason);
        }
    }

    /**
     * ব্রাউজার অ্যাড্রেস বার চেক এবং ক্ষতিকর সাইট ব্লকিং
     */
    private boolean checkAndFilterBrowserUrl(String browserPkg) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;

        String[] urlBarIds = {
                "com.android.chrome:id/url_bar",
                "com.sec.android.app.sbrowser:id/location_bar_edit_text",
                "com.microsoft.emmx:id/url_bar",
                "org.mozilla.firefox:id/mozac_browser_toolbar_url_view",
                "com.opera.browser:id/url_field",
                "com.brave.browser:id/url_bar"
        };

        String currentUrl = null;
        for (String id : urlBarIds) {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(id);
            if (nodes != null && !nodes.isEmpty()) {
                AccessibilityNodeInfo urlNode = nodes.get(0);
                if (urlNode != null && urlNode.getText() != null) {
                    currentUrl = urlNode.getText().toString().trim().toLowerCase(Locale.ROOT);
                }
                if (urlNode != null) urlNode.recycle();
                break;
            }
        }
        root.recycle();

        if (!TextUtils.isEmpty(currentUrl) && !currentUrl.contains(" ")) {
            return evaluateAndBlockUrl(browserPkg, currentUrl);
        }
        return false;
    }

    private boolean evaluateAndBlockUrl(String browserPkg, String url) {
        boolean isBlocked = false;
        String reason = "";

        // কাস্টম ব্লকলিস্ট ডোমেন
        for (String domain : blockedDomainsCache) {
            if (url.contains(domain.toLowerCase(Locale.ROOT))) {
                isBlocked = true;
                reason = "BLOCKED_DOMAIN";
                break;
            }
        }

        // অ্যাডাল্ট / জুয়া / ক্ষতিকর কি-ওয়ার্ড
        if (!isBlocked && blockAdultSites) {
            String[] adultKeywords = {
                    "xxx", "porn", "xvideos", "xnxx", "adult", "sex", "bet365", "casino", "gambling", "1xbet"
            };
            for (String kw : adultKeywords) {
                if (url.contains(kw)) {
                    isBlocked = true;
                    reason = "ADULT_CONTENT";
                    break;
                }
            }
        }

        if (isBlocked) {
            lastBlockedUrl = url;
            blockAppNow(browserPkg, REASON_WEB_BLOCKED);

            String deviceId = prefsHelper.getDeviceId();
            if (!TextUtils.isEmpty(deviceId)) {
                String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
                uploadWebHistoryLog(deviceId, today, url, true, reason);
                firebaseHelper.sendAlert(deviceId, "WEB_BLOCKED", "ক্ষতিকর সাইট ভিজিটের চেষ্টা ব্লক করা হয়েছে: " + url + " (" + reason + ")");
            }
            return true;
        }
        return false;
    }

    /**
     * বাচ্চা চ্যাটবক্সে কী লিখছে তা ট্র্যাক করে পাঠানো
     */
    private void handleOutgoingChatCapture(AccessibilityEvent event, String packageName) {
        int eventType = event.getEventType();

        if (eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
            List<CharSequence> texts = event.getText();
            if (texts != null && !texts.isEmpty()) {
                CharSequence cs = texts.get(0);
                if (cs != null) {
                    String str = cs.toString().trim();
                    if (!TextUtils.isEmpty(str)) {
                        lastCapturedTypedText = str;
                        lastTypedTime = System.currentTimeMillis();
                    }
                }
            }
        } else if (eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            long now = System.currentTimeMillis();
            // ইউজার টেক্সট টাইপ করে সেন্ড বাটনে ক্লিক করলে
            if (!TextUtils.isEmpty(lastCapturedTypedText) && (now - lastTypedTime < 5000L)) {
                String messageToSend = lastCapturedTypedText;
                lastCapturedTypedText = ""; // রিসেট

                String deviceId = prefsHelper.getDeviceId();
                if (!TextUtils.isEmpty(deviceId)) {
                    String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
                    String appName = AppInfoHelper.getAppName(this, packageName);
                    if (TextUtils.isEmpty(appName)) {
                        appName = getCleanMessagingAppName(packageName);
                    }
                    uploadChatMessageLog(deviceId, today, appName, packageName, "Child (Self)", messageToSend, "OUTGOING", now);
                }
            }
        }
    }

    private void uploadChatMessageLog(String deviceId, String date, String appName, String pkg, String sender, String message, String direction, long timestamp) {
        try {
            DatabaseReference ref = FirebaseDatabase.getInstance()
                    .getReference("devices")
                    .child(deviceId)
                    .child("chats")
                    .child(date)
                    .push();

            Map<String, Object> map = new HashMap<>();
            map.put("app", appName);
            map.put("package", FirebaseHelper.sanitizePackageKey(pkg));
            map.put("sender", sender);
            map.put("message", message);
            map.put("direction", direction);
            map.put("timestamp", timestamp);

            ref.setValue(map);
        } catch (Exception ignored) {}
    }

    private void uploadWebHistoryLog(String deviceId, String date, String url, boolean blocked, String reason) {
        try {
            DatabaseReference ref = FirebaseDatabase.getInstance()
                    .getReference("devices")
                    .child(deviceId)
                    .child("webHistory")
                    .child(date)
                    .push();

            Map<String, Object> map = new HashMap<>();
            map.put("url", url);
            map.put("blocked", blocked);
            map.put("reason", reason);
            map.put("timestamp", System.currentTimeMillis());

            ref.setValue(map);
        } catch (Exception ignored) {}
    }

    private boolean isBrowserApp(String pkg) {
        return pkg.equals("com.android.chrome")
                || pkg.equals("com.sec.android.app.sbrowser")
                || pkg.equals("com.microsoft.emmx")
                || pkg.equals("org.mozilla.firefox")
                || pkg.equals("com.opera.browser")
                || pkg.equals("com.opera.mini.native")
                || pkg.equals("com.brave.browser");
    }

    private boolean isMessagingApp(String pkg) {
        return pkg.equals("com.whatsapp")
                || pkg.equals("com.whatsapp.w4b")
                || pkg.equals("com.facebook.orca")
                || pkg.equals("org.telegram.messenger")
                || pkg.equals("com.instagram.android")
                || pkg.equals("com.google.android.apps.messaging")
                || pkg.equals("com.samsung.android.messaging")
                || pkg.equals("com.snapchat.android");
    }

    private String getCleanMessagingAppName(String pkg) {
        if (pkg.contains("whatsapp")) return "WhatsApp";
        if (pkg.contains("orca")) return "Messenger";
        if (pkg.contains("telegram")) return "Telegram";
        if (pkg.contains("instagram")) return "Instagram";
        if (pkg.contains("messaging")) return "SMS";
        if (pkg.contains("snapchat")) return "Snapchat";
        return pkg;
    }

    /**
     * Settings-এর স্পেসিফিক প্রটেকশন পেজ (App Info/Accessibility/Device Admin/Uninstall) ও Play Store শনাক্ত করা
     */
    private boolean isTamperScreen(String packageName) {
        if (prefsHelper.isGuardPlayStoreEnabled() && "com.android.vending".equals(packageName)) {
            return true;
        }
        if (!prefsHelper.isGuardSettingsEnabled()) {
            return false;
        }

        boolean isSettingsOrInstaller = packageName.contains("settings")
                || packageName.contains("packageinstaller")
                || packageName.contains("securitycenter");

        if (!isSettingsOrInstaller) return false;

        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;

        boolean sensitive = containsSensitiveText(root, new int[]{0});
        root.recycle();
        return sensitive;
    }

    private boolean containsSensitiveText(AccessibilityNodeInfo node, int[] visitedCount) {
        if (node == null || visitedCount[0] > 45) return false;
        visitedCount[0]++;

        CharSequence text = node.getText();
        CharSequence desc = node.getContentDescription();
        if (matchesSensitiveKeyword(text) || matchesSensitiveKeyword(desc)) {
            return true;
        }

        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                boolean found = containsSensitiveText(child, visitedCount);
                child.recycle();
                if (found) return true;
            }
        }
        return false;
    }

    private boolean matchesSensitiveKeyword(CharSequence cs) {
        if (TextUtils.isEmpty(cs)) return false;
        String s = cs.toString().toLowerCase(Locale.US);
        return s.contains("child guard")
                || s.contains("চাইল্ড গার্ড")
                || s.contains("child guard app blocker")
                || s.contains("device admin")
                || s.contains("ডিভাইস অ্যাডমিন")
                || s.contains("accessibility")
                || s.contains("অ্যাক্সেসিবিলিটি")
                || s.contains("developer options")
                || s.contains("force stop")
                || s.contains("restricted setting");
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
        if (essentialWhitelist.contains(packageName)) return true;
        if (packageName.equals(getDefaultLauncherPackage())) return true;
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
        refreshUsageIfNeeded();

        if (isWithinAnySchedule()) {
            return REASON_SLEEP_SCHEDULE;
        }
        if (!studyAppsCache.contains(packageName) && isDailyLimitExceeded()) {
            return REASON_DAILY_LIMIT;
        }
        if (isPerAppLimitExceeded(packageName)) {
            return REASON_APP_TIME_LIMIT;
        }
        Set<String> currentBlocked = blockedAppsCache.isEmpty()
                ? prefsHelper.getBlockedApps()
                : blockedAppsCache;
        if (currentBlocked.contains(packageName)) {
            return REASON_APP_BLOCKED;
        }
        return null;
    }

    private void refreshUsageIfNeeded() {
        long now = System.currentTimeMillis();
        if (now - lastUsageCheckTime > USAGE_CHECK_INTERVAL_MS) {
            lastUsageCheckTime = now;
            long todayTotal = AppInfoHelper.getTodayTotalUsageMinutes(this);
            prefsHelper.setTodayScreenTimeMin(todayTotal);

            Map<String, Long> perApp = AppInfoHelper.getTodayAppUsageMinutes(this);
            appUsageCache.clear();
            appUsageCache.putAll(perApp);

            // Study-to-Earn: প্রতি ২ মিনিট পড়াশোনার অ্যাপে ১ মিনিট বোনাস
            long studyTotal = 0L;
            for (String studyPkg : studyAppsCache) {
                Long u = appUsageCache.get(studyPkg);
                if (u != null) studyTotal += u;
            }
            dynamicStudyBonusMin = (int) (studyTotal / 2L);
        }
    }

    private boolean isWithinAnySchedule() {
        String sleepStart = prefsHelper.getSleepStart();
        String sleepEnd = prefsHelper.getSleepEnd();
        if (isNowWithinTimeRange(sleepStart, sleepEnd)) {
            return true;
        }

        String todayShort = new SimpleDateFormat("EEE", Locale.US)
                .format(new Date()).toUpperCase(Locale.US);

        for (String slot : multiSchedulesCache) {
            String[] parts = slot.split("\\|");
            if (parts.length >= 2) {
                String days = parts.length >= 3 ? parts[2].toUpperCase(Locale.US) : "ALL";
                if (days.contains("ALL") || days.contains(todayShort)) {
                    if (isNowWithinTimeRange(parts[0], parts[1])) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean isNowWithinTimeRange(String startStr, String endStr) {
        if (TextUtils.isEmpty(startStr) || TextUtils.isEmpty(endStr)) return false;
        try {
            SimpleDateFormat sdf = new SimpleDateFormat("HH:mm", Locale.US);
            Date startTime = sdf.parse(startStr);
            Date endTime = sdf.parse(endStr);
            Calendar nowCal = Calendar.getInstance();
            String nowStr = String.format(Locale.US, "%02d:%02d",
                    nowCal.get(Calendar.HOUR_OF_DAY), nowCal.get(Calendar.MINUTE));
            Date nowTime = sdf.parse(nowStr);
            if (startTime == null || endTime == null || nowTime == null) return false;

            long s = startTime.getTime(), e = endTime.getTime(), n = nowTime.getTime();
            if (s < e) return n >= s && n < e;
            if (s > e) return n >= s || n < e;
        } catch (ParseException ignored) {}
        return false;
    }

    private boolean isDailyLimitExceeded() {
        int baseLimit = prefsHelper.getDailyLimitMin();
        if (baseLimit <= 0) return false;

        int approvedBonus = prefsHelper.getTodayBonusMin(AppInfoHelper.getTodayDateKey());
        int effectiveLimit = baseLimit + dynamicStudyBonusMin + approvedBonus;
        boolean exceeded = prefsHelper.getTodayScreenTimeMin() >= effectiveLimit;
        prefsHelper.setDailyLimitReached(exceeded);
        return exceeded;
    }

    private boolean isPerAppLimitExceeded(String packageName) {
        Integer appLimit = perAppLimitsCache.get(packageName);
        if (appLimit == null || appLimit <= 0) return false;
        Long used = appUsageCache.get(packageName);
        return used != null && used >= appLimit;
    }

    private void blockAppNow(String packageName, String reason) {
        long now = System.currentTimeMillis();
        if (packageName.equals(lastBlockedPackage) && (now - lastBlockLaunchTime) < BLOCK_COOLDOWN_MS) {
            return;
        }
        lastBlockedPackage = packageName;
        lastBlockLaunchTime = now;

        // Android 14/15/16 BAL Bypass: আগে ব্যাকগ্রাউন্ডে পাঠিয়ে ওভারলে প্রদর্শন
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
            MaterialButton btnRequestTime = overlayView.findViewById(R.id.btnRequestTime);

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
            } else if (REASON_APP_TIME_LIMIT.equals(reason)) {
                tvTitle.setText(R.string.block_title_app_limit);
                tvSubtitle.setText(getString(R.string.block_desc_app_limit, appName));
            } else if (REASON_TAMPER_GUARD.equals(reason)) {
                tvTitle.setText(R.string.block_title_tamper);
                tvSubtitle.setText(R.string.block_desc_tamper);
                btnRequestTime.setVisibility(View.GONE);
            } else if (REASON_WEB_BLOCKED.equals(reason)) {
                tvTitle.setText("ওয়েবসাইট ব্লক করা হয়েছে 🛡️");
                tvSubtitle.setText(TextUtils.isEmpty(lastBlockedUrl)
                        ? "নিরাপত্তাজনিত কারণে এই সাইটটি দেখার অনুমতি নেই।"
                        : "সুরক্ষার জন্য ব্লক করা হয়েছে: " + lastBlockedUrl);
                btnRequestTime.setVisibility(View.GONE);
            } else {
                tvTitle.setText(R.string.block_title_app);
                tvSubtitle.setText(TextUtils.isEmpty(appName)
                        ? getString(R.string.block_desc_app_generic)
                        : getString(R.string.block_desc_app_named, appName));
            }

            btnRequestTime.setOnClickListener(v -> {
                btnRequestTime.setEnabled(false);
                firebaseHelper.sendTimeRequest(prefsHelper.getDeviceId(), packageName, appName, reason);
                Toast.makeText(this, R.string.msg_request_sent, Toast.LENGTH_SHORT).show();
            });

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
                            prefsHelper.resetWrongPinCount();
                            String target = (REASON_APP_BLOCKED.equals(reason) || REASON_APP_TIME_LIMIT.equals(reason))
                                    ? packageName : PrefsHelper.BYPASS_GLOBAL;
                            prefsHelper.grantPinBypass(target, 5 * 60_000L);
                            Toast.makeText(this, R.string.msg_pin_bypass_granted, Toast.LENGTH_SHORT).show();
                            removeBlockOverlay();
                        } else {
                            int wrongCount = prefsHelper.incrementWrongPinCount();
                            if (wrongCount >= 3 && prefsHelper.isDeviceLinked()) {
                                prefsHelper.resetWrongPinCount();
                                firebaseHelper.logTamperAudit(prefsHelper.getDeviceId(),
                                        "TAMPER_WRONG_PIN", "শিশুর ফোনে পরপর ৩ বার ভুল PIN দেওয়া হয়েছে!");
                            }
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
            } catch (Exception ignored) {}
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
            if (requestListener != null) {
                firebaseHelper.removeTimeRequestsListener(deviceId, requestListener);
                requestListener = null;
            }
            firebaseHelper.sendAlert(
                    deviceId,
                    "SERVICE_STOPPED",
                    "শিশুর ফোনে Accessibility প্রটেকশন সার্ভিস বন্ধ করা হয়েছে!"
            );
        }
    }
}