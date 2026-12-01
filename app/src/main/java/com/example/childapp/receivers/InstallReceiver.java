package com.example.childapp.receivers;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.text.TextUtils;

import com.example.childapp.utils.AppInfoHelper;
import com.example.childapp.utils.FirebaseHelper;
import com.example.childapp.utils.PrefsHelper;

import java.util.Set;

/**
 * InstallReceiver (Pro):
 * নতুন অ্যাপ ইনস্টল হলে Firebase-এ আপলোড করে এবং Auto-Lock চালু থাকলে সাথে সাথে ব্লকলিস্টে যোগ করে
 */
public class InstallReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getData() == null) return;

        boolean isReplacing = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false);
        if (!Intent.ACTION_PACKAGE_ADDED.equals(intent.getAction()) || isReplacing) {
            return;
        }

        String packageName = intent.getData().getSchemeSpecificPart();
        if (TextUtils.isEmpty(packageName) || packageName.equals(context.getPackageName())) {
            return;
        }

        PrefsHelper prefsHelper = new PrefsHelper(context);
        if (!prefsHelper.isDeviceLinked()) return;

        String deviceId = prefsHelper.getDeviceId();
        String appName = AppInfoHelper.getAppName(context, packageName);
        boolean autoLock = prefsHelper.isAutoLockNewApps();

        // লোকালি সাথে সাথে ব্লক লিস্টে যোগ করা
        if (autoLock) {
            Set<String> blocked = prefsHelper.getBlockedApps();
            blocked.add(packageName);
            prefsHelper.setBlockedApps(blocked);
        }

        FirebaseHelper firebaseHelper = new FirebaseHelper(context);
        firebaseHelper.ensureSignedIn(success -> {
            if (success) {
                firebaseHelper.uploadSingleApp(deviceId, packageName, appName);
                if (autoLock) {
                    firebaseHelper.autoAddBlockedApp(deviceId, packageName);
                    firebaseHelper.sendAlert(
                            deviceId,
                            "NEW_APP_AUTO_LOCKED",
                            "নতুন অ্যাপ ইনস্টল ও অটো-লক করা হয়েছে: " + appName + " (" + packageName + ")"
                    );
                } else {
                    firebaseHelper.sendAlert(
                            deviceId,
                            "NEW_APP_INSTALLED",
                            "শিশুর ফোনে নতুন অ্যাপ ইনস্টল হয়েছে: " + appName + " (" + packageName + ")"
                    );
                }
            }
        });
    }
}