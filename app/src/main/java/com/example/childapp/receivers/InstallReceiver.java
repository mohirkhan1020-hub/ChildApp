package com.example.childapp.receivers;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.text.TextUtils;
import android.util.Log;

import com.example.childapp.utils.AppInfoHelper;
import com.example.childapp.utils.FirebaseHelper;
import com.example.childapp.utils.PrefsHelper;

/**
 * InstallReceiver:
 * ফোনে নতুন কোনো অ্যাপ ইনস্টল হলে প্যারেন্টকে Firebase-এ অ্যালার্ট ও অ্যাপের নাম আপলোড করে
 */
public class InstallReceiver extends BroadcastReceiver {

    private static final String TAG = "InstallReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getData() == null) return;

        // শুধু নতুন ইনস্টল ধরার জন্য অ্যাপ আপডেট ইগনোর করা
        boolean isReplacing = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false);
        if (!Intent.ACTION_PACKAGE_ADDED.equals(intent.getAction()) || isReplacing) {
            return;
        }

        String packageName = intent.getData().getSchemeSpecificPart();
        if (TextUtils.isEmpty(packageName) || packageName.equals(context.getPackageName())) {
            return;
        }

        PrefsHelper prefsHelper = new PrefsHelper(context);
        if (!prefsHelper.isDeviceLinked()) {
            return;
        }

        String deviceId = prefsHelper.getDeviceId();
        String appName = AppInfoHelper.getAppName(context, packageName);
        Log.d(TAG, "New app installed: " + appName + " (" + packageName + ")");

        FirebaseHelper firebaseHelper = new FirebaseHelper(context);
        firebaseHelper.ensureSignedIn(success -> {
            if (success) {
                firebaseHelper.uploadSingleApp(deviceId, packageName, appName);
                firebaseHelper.sendAlert(
                        deviceId,
                        "NEW_APP_INSTALLED",
                        "শিশুর ফোনে নতুন অ্যাপ ইনস্টল হয়েছে: " + appName + " (" + packageName + ")"
                );
            }
        });
    }
}
