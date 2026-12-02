package com.example.childapp.receivers;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.CallLog;
import android.provider.ContactsContract;
import android.telecom.TelecomManager;
import android.telephony.TelephonyManager;
import android.text.TextUtils;

import com.example.childapp.utils.AppInfoHelper;
import com.example.childapp.utils.FirebaseHelper;
import com.example.childapp.utils.PrefsHelper;

public class CallReceiver extends BroadcastReceiver {

    private static long lastLoggedCallTimestamp = 0L;

    @SuppressLint("MissingPermission")
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !TelephonyManager.ACTION_PHONE_STATE_CHANGED.equals(intent.getAction())) {
            return;
        }

        PrefsHelper prefsHelper = new PrefsHelper(context);
        if (!prefsHelper.isDeviceLinked()) return;

        String stateStr = intent.getStringExtra(TelephonyManager.EXTRA_STATE);
        if (stateStr == null) return;

        FirebaseHelper firebaseHelper = new FirebaseHelper(context);
        String deviceId = prefsHelper.getDeviceId();

        if (TelephonyManager.EXTRA_STATE_RINGING.equals(stateStr)) {
            String incomingNumber = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER);
            if (!TextUtils.isEmpty(incomingNumber) && prefsHelper.isBlockUnknownCallsEnabled()) {
                if (!isNumberInContacts(context, incomingNumber)) {
                    rejectOrSilenceCall(context);
                    firebaseHelper.uploadCallLog(deviceId, AppInfoHelper.getTodayDateKey(),
                            incomingNumber, "Unknown Caller", "BLOCKED", 0, System.currentTimeMillis());
                    firebaseHelper.sendAlert(deviceId, "UNKNOWN_CALL_BLOCKED",
                            "🚫 অপরিচিত কল ব্লক করা হয়েছে: " + incomingNumber);
                }
            }
        } else if (TelephonyManager.EXTRA_STATE_IDLE.equals(stateStr)) {
            // সিস্টেম কল লগ আপডেট করার জন্য ১.৫ সেকেন্ড অপেক্ষা করে আসল লগ রিড করা
            final Context appCtx = context.getApplicationContext();
            new Handler(Looper.getMainLooper()).postDelayed(() -> syncLatestSystemCallLog(appCtx), 1500L);
        }
    }

    @SuppressLint("MissingPermission")
    private void syncLatestSystemCallLog(Context context) {
        PrefsHelper prefsHelper = new PrefsHelper(context);
        FirebaseHelper firebaseHelper = new FirebaseHelper(context);
        String deviceId = prefsHelper.getDeviceId();

        try {
            Cursor cursor = context.getContentResolver().query(
                    CallLog.Calls.CONTENT_URI,
                    new String[]{
                            CallLog.Calls.NUMBER,
                            CallLog.Calls.CACHED_NAME,
                            CallLog.Calls.TYPE,
                            CallLog.Calls.DURATION,
                            CallLog.Calls.DATE
                    },
                    null, null,
                    CallLog.Calls.DATE + " DESC"
            );

            if (cursor != null) {
                if (cursor.moveToFirst()) {
                    int numIdx = cursor.getColumnIndex(CallLog.Calls.NUMBER);
                    int nameIdx = cursor.getColumnIndex(CallLog.Calls.CACHED_NAME);
                    int typeIdx = cursor.getColumnIndex(CallLog.Calls.TYPE);
                    int durIdx = cursor.getColumnIndex(CallLog.Calls.DURATION);
                    int dateIdx = cursor.getColumnIndex(CallLog.Calls.DATE);

                    String number = numIdx != -1 ? cursor.getString(numIdx) : "";
                    String name = nameIdx != -1 ? cursor.getString(nameIdx) : "";
                    int typeInt = typeIdx != -1 ? cursor.getInt(typeIdx) : CallLog.Calls.INCOMING_TYPE;
                    long duration = durIdx != -1 ? cursor.getLong(durIdx) : 0L;
                    long callDate = dateIdx != -1 ? cursor.getLong(dateIdx) : 0L;

                    if (callDate > lastLoggedCallTimestamp && !TextUtils.isEmpty(number)) {
                        lastLoggedCallTimestamp = callDate;
                        if (TextUtils.isEmpty(name)) {
                            name = getContactName(context, number);
                        }

                        String callType;
                        if (typeInt == CallLog.Calls.OUTGOING_TYPE) callType = "OUTGOING";
                        else if (typeInt == CallLog.Calls.MISSED_TYPE) callType = "MISSED";
                        else if (typeInt == CallLog.Calls.REJECTED_TYPE || typeInt == CallLog.Calls.BLOCKED_TYPE) callType = "BLOCKED";
                        else callType = "INCOMING";

                        String today = AppInfoHelper.getTodayDateKey();
                        firebaseHelper.uploadCallLog(deviceId, today, number, name, callType, duration, callDate);
                    }
                }
                cursor.close();
            }
        } catch (SecurityException ignored) {}
    }

    private boolean isNumberInContacts(Context context, String number) {
        try {
            Uri uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number));
            Cursor cursor = context.getContentResolver().query(uri, new String[]{ContactsContract.PhoneLookup.DISPLAY_NAME}, null, null, null);
            if (cursor != null) {
                boolean exists = cursor.moveToFirst();
                cursor.close();
                return exists;
            }
        } catch (Exception ignored) {}
        return false;
    }

    private String getContactName(Context context, String number) {
        try {
            Uri uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number));
            Cursor cursor = context.getContentResolver().query(uri, new String[]{ContactsContract.PhoneLookup.DISPLAY_NAME}, null, null, null);
            if (cursor != null) {
                if (cursor.moveToFirst()) {
                    int nameIndex = cursor.getColumnIndex(ContactsContract.PhoneLookup.DISPLAY_NAME);
                    String name = nameIndex != -1 ? cursor.getString(nameIndex) : number;
                    cursor.close();
                    return name;
                }
                cursor.close();
            }
        } catch (Exception ignored) {}
        return number;
    }

    @SuppressLint("MissingPermission")
    private void rejectOrSilenceCall(Context context) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                TelecomManager telecomManager = (TelecomManager) context.getSystemService(Context.TELECOM_SERVICE);
                if (telecomManager != null) {
                    telecomManager.endCall();
                    return;
                }
            }
        } catch (Exception ignored) {}
        try {
            AudioManager audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (audioManager != null) {
                audioManager.setRingerMode(AudioManager.RINGER_MODE_SILENT);
            }
        } catch (Exception ignored) {}
    }
}
