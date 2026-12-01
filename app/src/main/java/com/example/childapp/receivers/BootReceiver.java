package com.example.childapp.receivers;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import androidx.core.os.UserManagerCompat;

import com.example.childapp.services.FirebaseCommandService;
import com.example.childapp.utils.PrefsHelper;
import com.example.childapp.workers.ReportUploadWorker;
import com.example.childapp.workers.TimeLimitWorker;

/**
 * BootReceiver:
 * ফোন রিস্টার্ট বা অ্যাপ আপডেট হওয়ার সাথে সাথে সার্ভিস ও ওয়ার্কার auto-start করে
 */
public class BootReceiver extends BroadcastReceiver {

    private static final String TAG = "BootReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;

        String action = intent.getAction();
        Log.d(TAG, "Received action: " + action);

        // ডিভাইস আনলক হওয়ার আগে SharedPreferences অ্যাক্সেস করা নিরাপদ নয়
        if (!UserManagerCompat.isUserUnlocked(context)) {
            Log.d(TAG, "User not unlocked yet, skipping direct boot prefs read");
            return;
        }

        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || "android.intent.action.QUICKBOOT_POWERON".equals(action)) {

            PrefsHelper prefsHelper = new PrefsHelper(context);
            if (prefsHelper.isDeviceLinked()) {
                FirebaseCommandService.startService(context);
                TimeLimitWorker.schedule(context);
                ReportUploadWorker.schedule(context);
            }
        }
    }
}
