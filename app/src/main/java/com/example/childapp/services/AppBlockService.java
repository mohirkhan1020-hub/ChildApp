package com.example.childapp.services;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.animation.ObjectAnimator;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.PixelFormat;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract;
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
import com.example.childapp.models.Command;
import com.example.childapp.receivers.MyDeviceAdminReceiver;
import com.example.childapp.utils.AppInfoHelper;
import com.example.childapp.utils.ContactObserver;
import com.example.childapp.utils.FirebaseHelper;
import com.example.childapp.utils.LocationTelemetryHelper;
import com.example.childapp.utils.MediaWatcherHelper;
import com.example.childapp.utils.PrefsHelper;
import com.google.android.material.button.MaterialButton;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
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
    public static final String REASON_APP_APPROVAL_PENDING = "APP_APPROVAL_PENDING";
    public static final String REASON_REELS_QUOTA_EXCEEDED = "REELS_QUOTA_EXCEEDED";

    private static final long BLOCK_COOLDOWN_MS = 1000L;
    private static final long USAGE_CHECK_INTERVAL_MS = 30_000L;
    private static final long HEARTBEAT_INTERVAL_MS = 2 * 60 * 1000L;

    private PrefsHelper prefsHelper;
    private FirebaseHelper firebaseHelper;
    private MediaWatcherHelper mediaWatcherHelper;
    private WindowManager windowManager;

    private ValueEventListener settingsListener;
    private ValueEventListener requestListener;
    private ValueEventListener approvalsListener;
    private ValueEventListener lockListener;
    private ValueEventListener sirenListener;
    private ValueEventListener safeZoneListener;

    private DevicePolicyManager devicePolicyManager;
    private ComponentName adminComponent;
    private ContactObserver contactObserver;
    private MediaPlayer sirenPlayer;
    private boolean lowBatteryAlerted = false;
    private double lastSavedLat = 0, lastSavedLng = 0;
    private boolean safeZoneEnabled = false;
    private double safeLat = 0, safeLng = 0;
    private float safeRadius = 200f;
    private String safeZoneName = "Safe Zone";
    private Boolean wasInsideZone = null;

    private final Set<String> blockedAppsCache = new HashSet<>();
    private final Set<String> studyAppsCache = new HashSet<>();
    private final Map<String, Integer> perAppLimitsCache = new HashMap<>();
    private final List<String> multiSchedulesCache = new ArrayList<>();
    private final Map<String, Long> appUsageCache = new HashMap<>();
    private final Set<String> essentialWhitelist = new HashSet<>();

    private final Set<String> blockedDomainsCache = new HashSet<>();
    private boolean blockAdultSites = true;
    private String lastCapturedTypedText = "";
    private String activeChatPartner = "";
    private long lastTypedTime = 0L;
    private String lastBlockedUrl = "";

    private String lastLoggedYtTitle = "";
    private String lastLoggedYtSearch = "";
    private long lastYtLogTime = 0L;
    private long lastShortsActionTime = 0L;
    private String currentForegroundPkg = "";

    private String lastBlockedPackage = "";
    private long lastBlockLaunchTime = 0L;
    private long lastUsageCheckTime = 0L;
    private long lastTamperAlertTime = 0L;
    private int dynamicStudyBonusMin = 0;

    private View overlayView = null;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final Runnable heartbeatRunnable = new Runnable() {
        @Override
        public void run() {
            syncTelemetryAndLocation();
            mainHandler.postDelayed(this, HEARTBEAT_INTERVAL_MS);
        }
    };

    private final Runnable mediaWatcherRunnable = new Runnable() {
        @Override
        public void run() {
            if (mediaWatcherHelper != null && prefsHelper.isDeviceLinked()) {
                mediaWatcherHelper.scanRecentWhatsAppMedia();
            }
            mainHandler.postDelayed(this, 15_000L);
        }
    };

    private final Runnable reelsTickerRunnable = new Runnable() {
        @Override
        public void run() {
            if (prefsHelper.isDeviceLinked() && isReelsOrShortsApp(currentForegroundPkg)) {
                checkShortsAndReelsLive();
            }
            mainHandler.postDelayed(this, 2000L);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        prefsHelper = new PrefsHelper(this);
        firebaseHelper = new FirebaseHelper(this);
        mediaWatcherHelper = new MediaWatcherHelper(this);
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        devicePolicyManager = (DevicePolicyManager) getSystemService(Context.DEVICE_POLICY_SERVICE);
        adminComponent = MyDeviceAdminReceiver.getComponentName(this);
        initEssentialWhitelist();
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        AccessibilityServiceInfo info = getServiceInfo();
        if (info != null) {
            info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    | AccessibilityEvent.TYPE_WINDOWS_CHANGED
                    | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                    | AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
                    | AccessibilityEvent.TYPE_VIEW_CLICKED
                    | AccessibilityEvent.TYPE_VIEW_SCROLLED;
            info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
            info.flags = AccessibilityServiceInfo.DEFAULT
                    | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                    | AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                    | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
            info.notificationTimeout = 100;
            setServiceInfo(info);
        }

        prefsHelper.setServiceRunning(true);
        loadCachesFromPrefs();

        try {
            if (contactObserver == null) {
                contactObserver = new ContactObserver(this, mainHandler);
                getContentResolver().registerContentObserver(
                        ContactsContract.Contacts.CONTENT_URI, true, contactObserver);
            }
        } catch (Exception ignored) {}

        mainHandler.removeCallbacks(heartbeatRunnable);
        mainHandler.postDelayed(heartbeatRunnable, 5000L);

        mainHandler.removeCallbacks(mediaWatcherRunnable);
        mainHandler.postDelayed(mediaWatcherRunnable, 10_000L);

        mainHandler.removeCallbacks(reelsTickerRunnable);
        mainHandler.postDelayed(reelsTickerRunnable, 2000L);

        firebaseHelper.ensureSignedIn(ok -> {
            if (ok) {
                attachAllListeners();
                syncTelemetryAndLocation();
            }
        });
    }

    private void attachAllListeners() {
        attachSettingsListener();
        attachRequestListener();
        attachAppApprovalListener();
        attachCommandListeners();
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
        blockAdultSites = prefsHelper.isBlockAdultSitesEnabled();
        blockedDomainsCache.clear();
        blockedDomainsCache.addAll(prefsHelper.getBlockedDomains());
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

    private void syncTelemetryAndLocation() {
        if (prefsHelper == null || !prefsHelper.isDeviceLinked()) return;
        String deviceId = prefsHelper.getDeviceId();

        firebaseHelper.updateLastSeen(deviceId);
        prefsHelper.setLastSyncTime(System.currentTimeMillis());

        int battery = LocationTelemetryHelper.getBatteryPercent(this);
        boolean charging = LocationTelemetryHelper.isCharging(this);
        String network = LocationTelemetryHelper.getNetworkType(this);
        firebaseHelper.uploadTelemetry(deviceId, battery, charging, network);

        if (battery > 0 && battery <= 15 && !charging && !lowBatteryAlerted) {
            lowBatteryAlerted = true;
            firebaseHelper.sendAlert(deviceId, "LOW_BATTERY",
                    "🔋 সতর্কতা! শিশুর ফোনের চার্জ মাত্র " + battery + "% বাকি আছে।");
        } else if (battery > 25 || charging) {
            lowBatteryAlerted = false;
        }

        if (LocationTelemetryHelper.hasLocationPermission(this)) {
            LocationTelemetryHelper.fetchCurrentLocation(this, (lat, lng, accuracy) -> {
                boolean moved = lastSavedLat == 0
                        || LocationTelemetryHelper.distanceMeters(lat, lng, lastSavedLat, lastSavedLng) >= 40f;
                if (moved) {
                    lastSavedLat = lat;
                    lastSavedLng = lng;
                }
                firebaseHelper.uploadLocation(deviceId, lat, lng, accuracy,
                        AppInfoHelper.getTodayDateKey(), moved);
                checkSafeZone(deviceId, lat, lng);
            });
        }
    }

    private void checkSafeZone(String deviceId, double lat, double lng) {
        if (!safeZoneEnabled || (safeLat == 0 && safeLng == 0)) return;
        float dist = LocationTelemetryHelper.distanceMeters(lat, lng, safeLat, safeLng);
        boolean isInside = dist <= safeRadius;

        if (wasInsideZone != null && wasInsideZone != isInside) {
            if (isInside) {
                firebaseHelper.sendAlert(deviceId, "GEOFENCE_ENTER",
                        "📍 শিশু '" + safeZoneName + "' এরিয়ায় প্রবেশ করেছে।");
            } else {
                firebaseHelper.sendAlert(deviceId, "GEOFENCE_EXIT",
                        "🚨 সতর্কতা! শিশু '" + safeZoneName + "' সেফ জোনের বাইরে গেছে!");
            }
        }
        wasInsideZone = isInside;
    }

    private void attachCommandListeners() {
        if (!prefsHelper.isDeviceLinked()) return;
        String deviceId = prefsHelper.getDeviceId();
        if (TextUtils.isEmpty(deviceId)) return;

        if (lockListener == null) {
            lockListener = new ValueEventListener() {
                @Override public void onDataChange(@NonNull DataSnapshot snapshot) {
                    if (!snapshot.exists()) return;
                    boolean shouldLock = false;
                    Object val = snapshot.getValue();
                    if (val instanceof Boolean) shouldLock = (Boolean) val;
                    else {
                        Command cmd = snapshot.getValue(Command.class);
                        if (cmd != null && cmd.isActive()) shouldLock = true;
                    }
                    if (shouldLock) executeRemoteLock(deviceId);
                }
                @Override public void onCancelled(@NonNull DatabaseError error) {}
            };
            firebaseHelper.listenToLockCommand(deviceId, lockListener);
        }

        if (sirenListener == null) {
            sirenListener = new ValueEventListener() {
                @Override public void onDataChange(@NonNull DataSnapshot snapshot) {
                    if (Boolean.TRUE.equals(snapshot.getValue(Boolean.class))) {
                        playLoudSiren(deviceId);
                    } else if (Boolean.FALSE.equals(snapshot.getValue(Boolean.class))) {
                        stopSiren();
                    }
                }
                @Override public void onCancelled(@NonNull DatabaseError error) {}
            };
            firebaseHelper.listenToSirenCommand(deviceId, sirenListener);
        }

        if (safeZoneListener == null) {
            safeZoneListener = new ValueEventListener() {
                @Override public void onDataChange(@NonNull DataSnapshot s) {
                    safeZoneEnabled = Boolean.TRUE.equals(s.child("enabled").getValue(Boolean.class));
                    Object latObj = s.child("lat").getValue();
                    Object lngObj = s.child("lng").getValue();
                    Object radObj = s.child("radiusMeters").getValue();
                    String name = s.child("name").getValue(String.class);
                    if (latObj instanceof Number) safeLat = ((Number) latObj).doubleValue();
                    if (lngObj instanceof Number) safeLng = ((Number) lngObj).doubleValue();
                    if (radObj instanceof Number) safeRadius = ((Number) radObj).floatValue();
                    if (!TextUtils.isEmpty(name)) safeZoneName = name;
                }
                @Override public void onCancelled(@NonNull DatabaseError error) {}
            };
            firebaseHelper.listenToSafeZone(deviceId, safeZoneListener);
        }
    }

    private void executeRemoteLock(String deviceId) {
        if (devicePolicyManager != null && devicePolicyManager.isAdminActive(adminComponent)) {
            try { devicePolicyManager.lockNow(); } catch (SecurityException ignored) {}
        } else {
            firebaseHelper.sendAlert(deviceId, "LOCK_FAILED",
                    "Device Admin চালু না থাকায় রিমোট লক করা যায়নি।");
        }
        firebaseHelper.resetLockCommand(deviceId);
    }

    private void playLoudSiren(String deviceId) {
        stopSiren();
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                int maxVol = am.getStreamMaxVolume(AudioManager.STREAM_ALARM);
                am.setStreamVolume(AudioManager.STREAM_ALARM, maxVol, 0);
            }
            Uri alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
            if (alarmUri == null) alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);

            sirenPlayer = new MediaPlayer();
            sirenPlayer.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build());
            sirenPlayer.setDataSource(this, alarmUri);
            sirenPlayer.setLooping(true);
            sirenPlayer.prepare();
            sirenPlayer.start();

            mainHandler.postDelayed(() -> {
                stopSiren();
                firebaseHelper.resetSirenCommand(deviceId);
            }, 20_000L);
        } catch (Exception e) {
            Log.e(TAG, "Siren failed: " + e.getMessage());
            firebaseHelper.resetSirenCommand(deviceId);
        }
    }

    private void stopSiren() {
        if (sirenPlayer != null) {
            try {
                if (sirenPlayer.isPlaying()) sirenPlayer.stop();
                sirenPlayer.release();
            } catch (Exception ignored) {}
            sirenPlayer = null;
        }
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
                Set<String> newBlocked = parsePackageSet(snapshot.child("blockedApps"));
                blockedAppsCache.clear();
                blockedAppsCache.addAll(newBlocked);
                prefsHelper.setBlockedApps(newBlocked);

                Set<String> newStudy = parsePackageSet(snapshot.child("studyApps"));
                studyAppsCache.clear();
                studyAppsCache.addAll(newStudy);
                prefsHelper.setStudyApps(newStudy);

                Map<String, Integer> newLimits = new HashMap<>();
                for (DataSnapshot c : snapshot.child("perAppLimits").getChildren()) {
                    if (c.getKey() != null && c.getValue() instanceof Number) {
                        int min = ((Number) c.getValue()).intValue();
                        if (min > 0) newLimits.put(FirebaseHelper.unsanitizePackageKey(c.getKey()), min);
                    }
                }
                perAppLimitsCache.clear();
                perAppLimitsCache.putAll(newLimits);
                prefsHelper.setPerAppLimits(newLimits);

                List<String> newSchedules = new ArrayList<>();
                for (DataSnapshot c : snapshot.child("schedules").getChildren()) {
                    Object start = c.child("start").getValue();
                    Object end = c.child("end").getValue();
                    Object days = c.child("days").getValue();
                    if (start != null && end != null) {
                        newSchedules.add(start.toString() + "|" + end.toString() + "|" + (days != null ? days.toString() : "ALL"));
                    }
                }
                multiSchedulesCache.clear();
                multiSchedulesCache.addAll(newSchedules);
                prefsHelper.setMultiSchedules(newSchedules);

                DataSnapshot webSnap = snapshot.child("webSafety");
                if (webSnap.exists()) {
                    Boolean adult = webSnap.child("blockAdultSites").getValue(Boolean.class);
                    blockAdultSites = (adult != null) ? adult : true;
                    prefsHelper.setBlockAdultSitesEnabled(blockAdultSites);

                    Set<String> domains = new HashSet<>();
                    for (DataSnapshot d : webSnap.child("blockedDomains").getChildren()) {
                        Object val = d.getValue();
                        if (val instanceof String) domains.add(((String) val).toLowerCase(Locale.ROOT));
                    }
                    blockedDomainsCache.clear();
                    blockedDomainsCache.addAll(domains);
                    prefsHelper.setBlockedDomains(domains);
                }

                Boolean unknownCall = snapshot.child("blockUnknownCalls").getValue(Boolean.class);
                if (unknownCall != null) prefsHelper.setBlockUnknownCallsEnabled(unknownCall);

                Object reelsObj = snapshot.child("reelsQuotaMin").getValue();
                if (reelsObj instanceof Number) {
                    prefsHelper.setReelsQuotaMin(((Number) reelsObj).intValue());
                }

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

            @Override public void onCancelled(@NonNull DatabaseError error) {}
        };
        firebaseHelper.listenToSettings(deviceId, settingsListener);
    }

    private void attachRequestListener() {
        if (!prefsHelper.isDeviceLinked()) return;
        String deviceId = prefsHelper.getDeviceId();
        if (TextUtils.isEmpty(deviceId)) return;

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
                                    "প্যারেন্ট +" + mins + " মিনিট অনুমোদন করেছেন!", Toast.LENGTH_LONG).show();
                        });
                    }
                }
            }
            @Override public void onCancelled(@NonNull DatabaseError error) {}
        };
        firebaseHelper.listenToTimeRequests(deviceId, requestListener);
    }

    private void attachAppApprovalListener() {
        if (!prefsHelper.isDeviceLinked()) return;
        String deviceId = prefsHelper.getDeviceId();
        if (TextUtils.isEmpty(deviceId)) return;

        approvalsListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                for (DataSnapshot c : snapshot.getChildren()) {
                    String status = c.child("status").getValue(String.class);
                    String pkg = c.child("packageName").getValue(String.class);
                    if ("APPROVED".equals(status) && !TextUtils.isEmpty(pkg)) {
                        prefsHelper.removePendingApprovalApp(pkg);
                        removeBlockOverlay();
                    }
                }
            }
            @Override public void onCancelled(@NonNull DatabaseError error) {}
        };
        FirebaseDatabase.getInstance()
                .getReference("requests").child(deviceId).child("appApprovals")
                .addValueEventListener(approvalsListener);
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

        if (settingsListener == null) attachAllListeners();

        int eventType = event.getEventType();
        String packageName = extractForegroundPackage(event);
        if (TextUtils.isEmpty(packageName)) return;

        currentForegroundPkg = packageName;

        if (isEssentialPackage(packageName)) {
            return;
        }

        // ১. নতুন অ্যাপ এপ্রুভাল চেক
        if (prefsHelper.getPendingApprovalApps().contains(packageName)) {
            blockAppNow(packageName, REASON_APP_APPROVAL_PENDING);
            return;
        }

        // ২. YouTube, Instagram Reels ও FB Reels মনিটরিং এবং ব্লকিং
        if (isReelsOrShortsApp(packageName)) {
            checkShortsAndReelsLive();
        }

        // ৩. নিখুঁত আউটগোয়িং চ্যাট ক্যাপচার (কেবল Send বাটনে চাপলে রেকর্ড হবে)
        if (isMessagingApp(packageName)) {
            handleOutgoingChatCapture(event, packageName);
            if (eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED || eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
                return;
            }
        }

        // ৪. ওয়েব ব্রাউজার ইউআরএল ফিল্টারিং
        if (isBrowserApp(packageName)) {
            if (checkAndFilterBrowserUrl(packageName)) {
                return;
            }
        }

        if (prefsHelper.isPinBypassActive(packageName)) {
            return;
        }

        // ৫. Anti-Tamper গার্ড
        if (isTamperScreen(packageName)) {
            long now = System.currentTimeMillis();
            if (now - lastTamperAlertTime > 10_000L) {
                lastTamperAlertTime = now;
                firebaseHelper.logTamperAudit(prefsHelper.getDeviceId(),
                        "TAMPER_SETTINGS_ACCESS", "সুরক্ষিত সেটিংস বা প্লে স্টোর খোলার চেষ্টা (" + packageName + ")");
            }
            blockAppNow(packageName, REASON_TAMPER_GUARD);
            return;
        }

        if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED || eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            return;
        }

        String blockReason = checkBlockCondition(packageName);
        if (blockReason != null) {
            blockAppNow(packageName, blockReason);
        }
    }

    private boolean isReelsOrShortsApp(String pkg) {
        return "com.google.android.youtube".equals(pkg)
                || "com.instagram.android".equals(pkg)
                || "com.facebook.katana".equals(pkg);
    }

    private void checkShortsAndReelsLive() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;

        try {
            String pkg = root.getPackageName() != null ? root.getPackageName().toString() : "";

            if ("com.google.android.youtube".equals(pkg)) {
                logYouTubeActivity(root);
            }

            if (prefsHelper.isPinBypassActive(pkg)) {
                return;
            }

            boolean inShortsPlayer = false;
            if ("com.google.android.youtube".equals(pkg)) {
                inShortsPlayer = isYouTubeShortsPlayerActive(root);
            } else if ("com.instagram.android".equals(pkg)) {
                inShortsPlayer = isInstagramReelsActive(root);
            } else if ("com.facebook.katana".equals(pkg)) {
                inShortsPlayer = isFacebookReelsActive(root);
            }

            if (inShortsPlayer) {
                String today = AppInfoHelper.getTodayDateKey();
                long quotaMin = prefsHelper.getReelsQuotaMin();
                long usedSec = prefsHelper.getTodayReelsSeconds(today);

                long now = System.currentTimeMillis();
                if (now - lastShortsActionTime >= 1900L) {
                    prefsHelper.addTodayReelsSeconds(today, 2L);
                    usedSec += 2L;
                }

                if (quotaMin <= 0 || usedSec >= (quotaMin * 60L)) {
                    if (now - lastShortsActionTime > 1200L) {
                        lastShortsActionTime = now;
                        performGlobalAction(GLOBAL_ACTION_BACK);
                        mainHandler.post(() -> {
                            Toast.makeText(AppBlockService.this,
                                    "শর্ট ভিডিও/রিলস দেখার অনুমতি নেই!",
                                    Toast.LENGTH_SHORT).show();
                            showBlockOverlay(pkg, REASON_REELS_QUOTA_EXCEEDED);
                        });
                    }
                }
            }
        } finally {
            root.recycle();
        }
    }

    private void logYouTubeActivity(AccessibilityNodeInfo root) {
        long now = System.currentTimeMillis();

        // ১. ভিডিও টাইটেল চেক
        String foundTitle = findTextByIds(root, new String[]{
                "com.google.android.youtube:id/video_title",
                "com.google.android.youtube:id/title"
        });

        // Fallback: প্লেয়ার থাকলে টাইটেল খোঁজা
        if (!TextUtils.isEmpty(foundTitle) && foundTitle.length() > 4
                && !foundTitle.equals(lastLoggedYtTitle) && (now - lastYtLogTime > 5000L)) {
            lastLoggedYtTitle = foundTitle;
            lastYtLogTime = now;
            firebaseHelper.uploadYoutubeLog(prefsHelper.getDeviceId(), AppInfoHelper.getTodayDateKey(),
                    foundTitle, "YouTube Video", "WATCHED");
        }

        // ২. সার্চ বক্স চেক
        String searchQuery = findTextByIds(root, new String[]{
                "com.google.android.youtube:id/search_edit_text"
        });
        if (!TextUtils.isEmpty(searchQuery) && searchQuery.length() > 2
                && !searchQuery.equals("Search YouTube") && !searchQuery.equals(lastLoggedYtSearch)) {
            lastLoggedYtSearch = searchQuery;
            firebaseHelper.uploadYoutubeLog(prefsHelper.getDeviceId(), AppInfoHelper.getTodayDateKey(),
                    "Searched: " + searchQuery, searchQuery, "SEARCHED");
        }
    }

    private String findTextByIds(AccessibilityNodeInfo root, String[] ids) {
        for (String id : ids) {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(id);
            if (nodes != null && !nodes.isEmpty()) {
                CharSequence txt = nodes.get(0).getText();
                for (AccessibilityNodeInfo n : nodes) n.recycle();
                if (txt != null) return txt.toString().trim();
            }
        }
        return null;
    }

    private boolean isYouTubeShortsPlayerActive(AccessibilityNodeInfo root) {
        String[] shortsPlayerIds = {
                "com.google.android.youtube:id/reel_watch_player",
                "com.google.android.youtube:id/reel_player_page_container",
                "com.google.android.youtube:id/reel_recycler",
                "com.google.android.youtube:id/reel_dyn_like",
                "com.google.android.youtube:id/reel_dyn_comment",
                "com.google.android.youtube:id/reel_dyn_share",
                "com.google.android.youtube:id/reel_progress_bar",
                "com.google.android.youtube:id/reel_main_container",
                "com.google.android.youtube:id/shorts_player_view_container"
        };
        for (String id : shortsPlayerIds) {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(id);
            if (nodes != null && !nodes.isEmpty()) {
                for (AccessibilityNodeInfo n : nodes) n.recycle();
                return true;
            }
        }
        return scanShortsIndicators(root, new int[]{0});
    }

    private boolean scanShortsIndicators(AccessibilityNodeInfo node, int[] visited) {
        if (node == null || visited[0] > 70) return false;
        visited[0]++;

        String viewId = node.getViewIdResourceName();
        if (viewId != null && (viewId.contains("reel_watch") || viewId.contains("reel_player") || viewId.contains("reel_recycler"))) {
            return true;
        }

        CharSequence text = node.getText();
        CharSequence desc = node.getContentDescription();

        if (node.isSelected() && ((text != null && "shorts".equalsIgnoreCase(text.toString().trim()))
                || (desc != null && "shorts".equalsIgnoreCase(desc.toString().trim())))) {
            return true;
        }

        if (desc != null) {
            String d = desc.toString().toLowerCase(Locale.US);
            if (d.contains("remix this short") || d.equals("remix") || d.contains("comment on this short")) {
                return true;
            }
        }

        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                boolean found = scanShortsIndicators(child, visited);
                child.recycle();
                if (found) return true;
            }
        }
        return false;
    }

    private boolean isInstagramReelsActive(AccessibilityNodeInfo root) {
        String[] instaIds = {
                "com.instagram.android:id/clips_viewer_view_pager",
                "com.instagram.android:id/clips_video_container"
        };
        for (String id : instaIds) {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(id);
            if (nodes != null && !nodes.isEmpty()) {
                for (AccessibilityNodeInfo n : nodes) n.recycle();
                return true;
            }
        }
        return false;
    }

    private boolean isFacebookReelsActive(AccessibilityNodeInfo root) {
        return scanFacebookReels(root, new int[]{0});
    }

    private boolean scanFacebookReels(AccessibilityNodeInfo node, int[] visited) {
        if (node == null || visited[0] > 45) return false;
        visited[0]++;
        CharSequence desc = node.getContentDescription();
        if (desc != null && desc.toString().toLowerCase(Locale.US).contains("reels player")) {
            return true;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                boolean found = scanFacebookReels(child, visited);
                child.recycle();
                if (found) return true;
            }
        }
        return false;
    }

    private boolean checkAndFilterBrowserUrl(String browserPkg) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;

        String currentUrl = findTextByIds(root, new String[]{
                "com.android.chrome:id/url_bar",
                "com.sec.android.app.sbrowser:id/location_bar_edit_text",
                "com.microsoft.emmx:id/url_bar",
                "org.mozilla.firefox:id/mozac_browser_toolbar_url_view",
                "com.opera.browser:id/url_field"
        });
        root.recycle();

        if (!TextUtils.isEmpty(currentUrl)) {
            currentUrl = currentUrl.toLowerCase(Locale.ROOT);
            if (!currentUrl.contains(" ")) {
                return evaluateAndBlockUrl(browserPkg, currentUrl);
            }
        }
        return false;
    }

    private boolean evaluateAndBlockUrl(String browserPkg, String url) {
        boolean isBlocked = false;
        String reason = "";

        for (String domain : blockedDomainsCache) {
            if (url.contains(domain.toLowerCase(Locale.ROOT))) {
                isBlocked = true;
                reason = "BLOCKED_DOMAIN";
                break;
            }
        }

        if (!isBlocked && blockAdultSites) {
            String[] adultKeywords = {"xxx", "porn", "xvideos", "xnxx", "adult", "sex", "bet365", "casino", "gambling"};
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
                String today = AppInfoHelper.getTodayDateKey();
                firebaseHelper.uploadWebLog(deviceId, today, url, true, reason);
                firebaseHelper.sendAlert(deviceId, "WEB_BLOCKED", "ক্ষতিকর সাইট ভিজিট ব্লক: " + url);
            }
            return true;
        }
        return false;
    }

    // আউটগোয়িং চ্যাট ক্যাপচার (শুধুমাত্র Send বাটনে চাপলেই পাঠাবে, এলোমেলো ক্লিকে নয়)
    private void handleOutgoingChatCapture(AccessibilityEvent event, String packageName) {
        int eventType = event.getEventType();

        // বর্তমান চ্যাটিং পার্টনারের নাম হেডার থেকে খুঁজে নেওয়া
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null) {
            String detectedPartner = extractChatHeaderName(root, packageName);
            if (!TextUtils.isEmpty(detectedPartner)) {
                activeChatPartner = detectedPartner;
                if (mediaWatcherHelper != null) {
                    mediaWatcherHelper.setActiveChatPartner(detectedPartner);
                }
            }
            root.recycle();
        }

        if (eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
            AccessibilityNodeInfo source = event.getSource();
            if (source != null) {
                String viewId = source.getViewIdResourceName() != null ? source.getViewIdResourceName().toLowerCase(Locale.US) : "";
                boolean isSearchBox = viewId.contains("search");
                boolean isEditable = source.isEditable();
                source.recycle();

                if (isEditable && !isSearchBox) {
                    List<CharSequence> texts = event.getText();
                    if (texts != null && !texts.isEmpty() && texts.get(0) != null) {
                        String str = texts.get(0).toString().trim();
                        if (!TextUtils.isEmpty(str) && !str.equals("Message") && !str.equals("Type a message")) {
                            lastCapturedTypedText = str;
                            lastTypedTime = System.currentTimeMillis();
                        }
                    }
                }
            }
        } else if (eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            AccessibilityNodeInfo clickedNode = event.getSource();
            if (clickedNode == null) return;

            boolean isSendButton = isSendButtonNode(clickedNode);
            clickedNode.recycle();

            long now = System.currentTimeMillis();
            if (isSendButton && !TextUtils.isEmpty(lastCapturedTypedText) && (now - lastTypedTime < 20_000L)) {
                String messageToSend = lastCapturedTypedText;
                lastCapturedTypedText = "";

                String deviceId = prefsHelper.getDeviceId();
                if (!TextUtils.isEmpty(deviceId)) {
                    String today = AppInfoHelper.getTodayDateKey();
                    String appName = getCleanMessagingAppName(packageName);
                    String partner = !TextUtils.isEmpty(activeChatPartner) ? activeChatPartner : appName;
                    firebaseHelper.uploadChatMessage(deviceId, today, appName, packageName,
                            partner, "Child", messageToSend, "OUTGOING", "TEXT", null, now);
                }
            }
        }
    }

    private boolean isSendButtonNode(AccessibilityNodeInfo node) {
        String id = node.getViewIdResourceName() != null ? node.getViewIdResourceName().toLowerCase(Locale.US) : "";
        String desc = node.getContentDescription() != null ? node.getContentDescription().toString().toLowerCase(Locale.US) : "";
        String text = node.getText() != null ? node.getText().toString().toLowerCase(Locale.US) : "";

        return id.contains("send") || desc.equals("send") || desc.contains("send message") || text.equals("send") || desc.contains("পাঠান");
    }

    private String extractChatHeaderName(AccessibilityNodeInfo root, String pkg) {
        String[] headerIds = {
                "com.whatsapp:id/conversation_contact_name",
                "com.whatsapp.w4b:id/conversation_contact_name",
                "com.facebook.orca:id/thread_title_name",
                "com.instagram.android:id/thread_title",
                "org.telegram.messenger:id/action_bar_title"
        };
        return findTextByIds(root, headerIds);
    }

    private boolean isBrowserApp(String pkg) {
        return pkg.equals("com.android.chrome")
                || pkg.equals("com.sec.android.app.sbrowser")
                || pkg.equals("com.microsoft.emmx")
                || pkg.equals("org.mozilla.firefox")
                || pkg.equals("com.opera.browser");
    }

    private boolean isMessagingApp(String pkg) {
        return pkg.equals("com.whatsapp")
                || pkg.equals("com.whatsapp.w4b")
                || pkg.equals("com.facebook.orca")
                || pkg.equals("org.telegram.messenger")
                || pkg.equals("com.instagram.android")
                || pkg.equals("com.google.android.apps.messaging")
                || pkg.equals("com.samsung.android.messaging");
    }

    private String getCleanMessagingAppName(String pkg) {
        if (pkg.contains("whatsapp")) return "WhatsApp";
        if (pkg.contains("orca")) return "Messenger";
        if (pkg.contains("telegram")) return "Telegram";
        if (pkg.contains("instagram")) return "Instagram";
        if (pkg.contains("messaging")) return "SMS";
        return pkg;
    }

    private boolean isTamperScreen(String packageName) {
        if (prefsHelper.isGuardPlayStoreEnabled() && "com.android.vending".equals(packageName)) {
            return true;
        }
        if (!prefsHelper.isGuardSettingsEnabled()) return false;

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
        if (matchesSensitiveKeyword(text) || matchesSensitiveKeyword(desc)) return true;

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
        return s.contains("child guard") || s.contains("accessibility")
                || s.contains("developer options") || s.contains("force stop");
    }

    private String extractForegroundPackage(AccessibilityEvent event) {
        if (event.getPackageName() != null) return event.getPackageName().toString();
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
        String defaultIme = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        if (!TextUtils.isEmpty(defaultIme)) {
            ComponentName imeComponent = ComponentName.unflattenFromString(defaultIme);
            return imeComponent != null && packageName.equals(imeComponent.getPackageName());
        }
        return false;
    }

    private String getDefaultLauncherPackage() {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.addCategory(Intent.CATEGORY_HOME);
        ResolveInfo resolveInfo = getPackageManager().resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
        if (resolveInfo != null && resolveInfo.activityInfo != null) {
            return resolveInfo.activityInfo.packageName;
        }
        return "";
    }

    private String checkBlockCondition(String packageName) {
        refreshUsageIfNeeded();

        if (isWithinAnySchedule()) return REASON_SLEEP_SCHEDULE;
        if (!studyAppsCache.contains(packageName) && isDailyLimitExceeded()) return REASON_DAILY_LIMIT;
        if (isPerAppLimitExceeded(packageName)) return REASON_APP_TIME_LIMIT;

        Set<String> currentBlocked = blockedAppsCache.isEmpty() ? prefsHelper.getBlockedApps() : blockedAppsCache;
        if (currentBlocked.contains(packageName)) return REASON_APP_BLOCKED;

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
        if (isNowWithinTimeRange(sleepStart, sleepEnd)) return true;

        String todayShort = new SimpleDateFormat("EEE", Locale.US).format(new Date()).toUpperCase(Locale.US);
        for (String slot : multiSchedulesCache) {
            String[] parts = slot.split("\\|");
            if (parts.length >= 2) {
                String days = parts.length >= 3 ? parts[2].toUpperCase(Locale.US) : "ALL";
                if (days.contains("ALL") || days.contains(todayShort)) {
                    if (isNowWithinTimeRange(parts[0], parts[1])) return true;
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
            String nowStr = String.format(Locale.US, "%02d:%02d", nowCal.get(Calendar.HOUR_OF_DAY), nowCal.get(Calendar.MINUTE));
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

        performGlobalAction(GLOBAL_ACTION_HOME);
        mainHandler.post(() -> showBlockOverlay(packageName, reason));
    }

    private void showBlockOverlay(String packageName, String reason) {
        removeBlockOverlay();
        if (windowManager == null) return;

        try {
            Context themedContext = new ContextThemeWrapper(this, R.style.Theme_ChildApp);
            overlayView = LayoutInflater.from(themedContext).inflate(R.layout.activity_block_screen, null);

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
            if (REASON_APP_APPROVAL_PENDING.equals(reason)) {
                tvTitle.setText("অ্যাপটি অনুমোদনের অপেক্ষায় ⏳");
                tvSubtitle.setText("প্যারেন্ট এই অ্যাপটি অনুমোদন দিলে তবেই ব্যবহার করা যাবে।");
                btnRequestTime.setVisibility(View.GONE);
            } else if (REASON_REELS_QUOTA_EXCEEDED.equals(reason)) {
                tvTitle.setText("রিলস/শর্টস ভিডিও নিষিদ্ধ 🎬");
                tvSubtitle.setText("শর্ট ভিডিও দেখার লিমিট শেষ। Back চেপে সাধারণ ভিডিও দেখুন।");
                btnRequestTime.setVisibility(View.GONE);
            } else if (REASON_WEB_BLOCKED.equals(reason)) {
                tvTitle.setText("ওয়েবসাইট ব্লক করা হয়েছে 🛡️");
                tvSubtitle.setText(TextUtils.isEmpty(lastBlockedUrl) ? "নিরাপত্তাজনিত কারণে নিষেধ।" : "সুরক্ষার জন্য ব্লক: " + lastBlockedUrl);
                btnRequestTime.setVisibility(View.GONE);
            } else if (REASON_TAMPER_GUARD.equals(reason)) {
                tvTitle.setText(R.string.block_title_tamper);
                tvSubtitle.setText(R.string.block_desc_tamper);
                btnRequestTime.setVisibility(View.GONE);
            } else {
                tvTitle.setText(R.string.block_title_app);
                tvSubtitle.setText(TextUtils.isEmpty(appName) ? getString(R.string.block_desc_app_generic) : getString(R.string.block_desc_app_named, appName));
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
                    pinDots[i].setBackgroundResource(i < len ? R.drawable.bg_pin_dot_filled : R.drawable.bg_pin_dot_empty);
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
                            prefsHelper.grantPinBypass(packageName, 5 * 60_000L);
                            Toast.makeText(this, R.string.msg_pin_bypass_granted, Toast.LENGTH_SHORT).show();
                            removeBlockOverlay();
                        } else {
                            int wrongCount = prefsHelper.incrementWrongPinCount();
                            if (wrongCount >= 3 && prefsHelper.isDeviceLinked()) {
                                prefsHelper.resetWrongPinCount();
                                firebaseHelper.logTamperAudit(prefsHelper.getDeviceId(), "TAMPER_WRONG_PIN", "শিশুর ফোনে ৩ বার ভুল PIN!");
                            }
                            tvPinError.setVisibility(View.VISIBLE);
                            ObjectAnimator.ofFloat(pinDotsContainer, "translationX", 0f, 25f, -25f, 25f, -25f, 15f, -15f, 6f, -6f, 0f).setDuration(450).start();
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
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_FULLSCREEN,
                    PixelFormat.TRANSLUCENT
            );
            params.gravity = Gravity.CENTER;
            windowManager.addView(overlayView, params);
        } catch (Exception e) {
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
        cleanupOnStop();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        cleanupOnStop();
        super.onDestroy();
    }

    private void cleanupOnStop() {
        removeBlockOverlay();
        stopSiren();
        mainHandler.removeCallbacks(heartbeatRunnable);
        mainHandler.removeCallbacks(mediaWatcherRunnable);
        mainHandler.removeCallbacks(reelsTickerRunnable);
        prefsHelper.setServiceRunning(false);

        if (contactObserver != null) {
            try { getContentResolver().unregisterContentObserver(contactObserver); } catch (Exception ignored) {}
        }

        if (prefsHelper.isDeviceLinked()) {
            String deviceId = prefsHelper.getDeviceId();
            if (settingsListener != null) firebaseHelper.removeSettingsListener(deviceId, settingsListener);
            if (requestListener != null) firebaseHelper.removeTimeRequestsListener(deviceId, requestListener);
            if (lockListener != null) firebaseHelper.removeLockListener(deviceId, lockListener);
            if (sirenListener != null) firebaseHelper.removeSirenListener(deviceId, sirenListener);
            if (safeZoneListener != null) firebaseHelper.removeSafeZoneListener(deviceId, safeZoneListener);
        }
    }
}