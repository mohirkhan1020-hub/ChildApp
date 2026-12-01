package com.example.childapp.receivers;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.text.TextUtils;

import com.example.childapp.utils.AppInfoHelper;
import com.example.childapp.utils.FirebaseHelper;
import com.example.childapp.utils.PrefsHelper;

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

        // অ্যাপটি পেন্ডিং এপ্রুভাল তালিকায় রাখা যাতে প্যারেন্ট অ্যাপ্রুভ না করা পর্যন্ত খুলতে না পারে
        prefsHelper.addPendingApprovalApp(packageName);

        FirebaseHelper firebaseHelper = new FirebaseHelper(context);
        firebaseHelper.ensureSignedIn(success -> {
            if (success) {
                firebaseHelper.uploadSingleApp(deviceId, packageName, appName);
                firebaseHelper.requestNewAppApproval(deviceId, packageName, appName);
            }
        });
    }
}
