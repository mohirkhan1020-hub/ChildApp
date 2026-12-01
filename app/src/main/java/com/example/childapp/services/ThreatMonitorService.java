package com.example.childapp.services;

import android.app.Notification;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;

import com.example.childapp.utils.AppInfoHelper;
import com.example.childapp.utils.FirebaseHelper;
import com.example.childapp.utils.PrefsHelper;

import java.util.Locale;

public class ThreatMonitorService extends NotificationListenerService {

    private static final String[] THREAT_KEYWORDS = {
            "kill", "suicide", "die", "drugs", "weed", "porn", "sex", "মরে যাব", "আত্মহত্যা"
    };

    private PrefsHelper prefsHelper;
    private FirebaseHelper firebaseHelper;

    @Override
    public void onCreate() {
        super.onCreate();
        prefsHelper = new PrefsHelper(this);
        firebaseHelper = new FirebaseHelper(this);
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null || sbn.getNotification() == null || prefsHelper == null) {
            return;
        }

        if (!prefsHelper.isDeviceLinked()) {
            return;
        }

        String packageName = sbn.getPackageName();
        if (packageName == null || !isTargetMessagingApp(packageName)) {
            return;
        }

        Bundle extras = sbn.getNotification().extras;
        if (extras == null) {
            return;
        }

        CharSequence titleChars = extras.getCharSequence(Notification.EXTRA_TITLE);
        String sender = (titleChars != null) ? titleChars.toString().trim() : "Unknown";

        CharSequence textChars = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
        if (TextUtils.isEmpty(textChars)) {
            textChars = extras.getCharSequence(Notification.EXTRA_TEXT);
        }

        if (TextUtils.isEmpty(textChars)) {
            return;
        }

        String fullMessage = textChars.toString().trim();
        long timestamp = sbn.getPostTime();
        String appName = getCleanAppName(packageName);
        String deviceId = prefsHelper.getDeviceId();
        String today = AppInfoHelper.getTodayDateKey();

        // ১. অ্যান্টি-ডিলিট লজিক: অপরপ্রান্ত থেকে মেসেজ ডিলিট করা হলে
        String lowerMessage = fullMessage.toLowerCase(Locale.ROOT);
        if (lowerMessage.contains("this message was deleted")
                || lowerMessage.contains("you deleted this message")
                || lowerMessage.contains("মেসেজটি মুছে ফেলা হয়েছে")) {
            firebaseHelper.markMessageAsDeleted(deviceId, today, sender);
            return;
        }

        // ২. মেসেজ ফায়ারবেসে স্টোর করা
        firebaseHelper.uploadChatMessage(deviceId, today, appName, packageName, sender, fullMessage, "INCOMING", timestamp);

        // ৩. ক্ষতিকর কি-ওয়ার্ড ডিটেকশন
        for (String keyword : THREAT_KEYWORDS) {
            if (lowerMessage.contains(keyword)) {
                firebaseHelper.sendAlert(
                        deviceId,
                        "THREAT_CHAT_KEYWORD",
                        "🚨 [" + appName + "] প্রেরক: " + sender + " | শব্দ: '" + keyword + "' | মেসেজ: " + fullMessage
                );
                break;
            }
        }
    }

    private boolean isTargetMessagingApp(String pkg) {
        return pkg.equals("com.whatsapp")
                || pkg.equals("com.whatsapp.w4b")
                || pkg.equals("com.facebook.orca")
                || pkg.equals("org.telegram.messenger")
                || pkg.equals("com.instagram.android")
                || pkg.equals("com.google.android.apps.messaging")
                || pkg.equals("com.samsung.android.messaging")
                || pkg.equals("com.snapchat.android");
    }

    private String getCleanAppName(String pkg) {
        if (pkg.contains("whatsapp")) return "WhatsApp";
        if (pkg.contains("orca")) return "Messenger";
        if (pkg.contains("telegram")) return "Telegram";
        if (pkg.contains("instagram")) return "Instagram";
        if (pkg.contains("messaging")) return "SMS";
        if (pkg.contains("snapchat")) return "Snapchat";
        return pkg;
    }
}