package com.example.childapp.receivers;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.provider.ContactsContract;
import android.telecom.TelecomManager;
import android.telephony.TelephonyManager;
import android.text.TextUtils;

import com.example.childapp.utils.AppInfoHelper;
import com.example.childapp.utils.FirebaseHelper;
import com.example.childapp.utils.PrefsHelper;

public class CallReceiver extends BroadcastReceiver {

    private static String lastState = TelephonyManager.EXTRA_STATE_IDLE;
    private static long callStartTime = 0L;
    private static String currentNumber = "";
    private static boolean isIncoming = false;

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
            isIncoming = true;
            currentNumber = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER);
            if (currentNumber == null) currentNumber = "Private Number";

            // ১. অপরিচিত নম্বর কল ব্লকার চেক
            if (prefsHelper.isBlockUnknownCallsEnabled() && !isNumberInContacts(context, currentNumber)) {
                rejectOrSilenceCall(context);
                String today = AppInfoHelper.getTodayDateKey();
                firebaseHelper.uploadCallLog(deviceId, today, currentNumber, "Unknown Caller", "BLOCKED", 0, System.currentTimeMillis());
                firebaseHelper.sendAlert(deviceId, "UNKNOWN_CALL_BLOCKED", "অপরিচিত নম্বর থেকে আসা কল ব্লক করা হয়েছে: " + currentNumber);
            }
        } else if (TelephonyManager.EXTRA_STATE_OFFHOOK.equals(stateStr)) {
            // কল রিসিভ বা আউটগোয়িং কল শুরু
            callStartTime = System.currentTimeMillis();
            if (!TelephonyManager.EXTRA_STATE_RINGING.equals(lastState)) {
                isIncoming = false; // আউটগোয়িং
            }
        } else if (TelephonyManager.EXTRA_STATE_IDLE.equals(stateStr)) {
            // কল শেষ (Hang up)
            if (callStartTime > 0) {
                long durationSeconds = (System.currentTimeMillis() - callStartTime) / 1000L;
                callStartTime = 0L;

                String today = AppInfoHelper.getTodayDateKey();
                String contactName = getContactName(context, currentNumber);
                String callType = isIncoming ? "INCOMING" : "OUTGOING";

                firebaseHelper.uploadCallLog(deviceId, today, currentNumber, contactName, callType, durationSeconds, System.currentTimeMillis());
            } else if (isIncoming && TelephonyManager.EXTRA_STATE_RINGING.equals(lastState)) {
                // মিসড কল
                String today = AppInfoHelper.getTodayDateKey();
                String contactName = getContactName(context, currentNumber);
                firebaseHelper.uploadCallLog(deviceId, today, currentNumber, contactName, "MISSED", 0, System.currentTimeMillis());
            }
        }

        lastState = stateStr;
    }

    private boolean isNumberInContacts(Context context, String number) {
        if (TextUtils.isEmpty(number) || "Private Number".equals(number)) return false;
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
        if (TextUtils.isEmpty(number)) return "Unknown";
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

        // Fallback: কল সাইলেন্ট করে দেওয়া
        try {
            AudioManager audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (audioManager != null) {
                audioManager.setRingerMode(AudioManager.RINGER_MODE_SILENT);
            }
        } catch (Exception ignored) {}
    }
}