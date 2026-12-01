package com.example.childapp.services;

import android.app.Notification;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;

import com.example.childapp.utils.FirebaseHelper;
import com.example.childapp.utils.PrefsHelper;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class ThreatMonitorService extends NotificationListenerService {

    // বিপজ্জনক বা অ্যালার্ট কি-ওয়ার্ড
    private static final String[] THREAT_KEYWORDS = {
            "kill", "suicide", "die", "drugs", "weed", "porn", "sex", "মরে যাব", "আত্মহত্যা"
    };

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null || sbn.getNotification() == null) {
            return;
        }

        String packageName = sbn.getPackageName();
        if (packageName == null || !isTargetMessagingApp(packageName)) {
            return; // শুধু চ্যাটিং অ্যাপগুলো ট্র্যাক করবে
        }

        Bundle extras = sbn.getNotification().extras;
        if (extras == null) {
            return;
        }

        // চ্যাট প্রেরকের নাম (Sender Name / Group Name)
        CharSequence titleChars = extras.getCharSequence(Notification.EXTRA_TITLE);
        String sender = (titleChars != null) ? titleChars.toString().trim() : "Unknown";

        // বাচ্চার সম্পূর্ণ চ্যাট টেক্সট (Full Chat Message)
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

        // ১. ফায়ারবেসে সম্পূর্ণ চ্যাট আপলোড (Daily Chat Log)
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(timestamp));
        FirebaseHelper.uploadChatMessage(today, appName, packageName, sender, fullMessage, "INCOMING", timestamp);

        // ২. কি-ওয়ার্ড চেক (Threat Detection)
        String lowerMessage = fullMessage.toLowerCase(Locale.ROOT);
        for (String keyword : THREAT_KEYWORDS) {
            if (lowerMessage.contains(keyword)) {
                FirebaseHelper.pushAlert(
                        "THREAT_CHAT_KEYWORD",
                        "🚨 [" + appName + "] Sender: " + sender + " | Word: '" + keyword + "' | Message: " + fullMessage
                );
                break;
            }
        }
    }

    private boolean isTargetMessagingApp(String pkg) {
        return pkg.equals("com.whatsapp")
                || pkg.equals("com.whatsapp.w4b")
                || pkg.equals("com.facebook.orca") // Messenger
                || pkg.equals("org.telegram.messenger")
                || pkg.equals("com.instagram.android")
                || pkg.equals("com.google.android.apps.messaging") // Google Messages
                || pkg.equals("com.samsung.android.messaging")     // Samsung Messages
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
