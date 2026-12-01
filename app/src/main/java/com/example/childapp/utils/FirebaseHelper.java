package com.example.childapp.utils;

import android.content.Context;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ServerValue;
import com.google.firebase.database.ValueEventListener;

import java.util.HashMap;
import java.util.Map;

/**
 * Firebase Realtime Database ও Anonymous Auth-এর সব Read/Write অপারেশন
 */
public class FirebaseHelper {

    private static final String TAG = "FirebaseHelper";

    private final FirebaseAuth auth;
    private final DatabaseReference rootRef;

    public interface AuthCallback {
        void onComplete(boolean success);
    }

    public interface LinkCallback {
        void onSuccess(String deviceId);
        void onFailure(String errorMessage);
    }

    public FirebaseHelper(@NonNull Context context) {
        auth = FirebaseAuth.getInstance();
        rootRef = FirebaseDatabase.getInstance().getReference();
    }

    /**
     * শিশুর ইনপুট ছাড়াই Firebase Anonymous Auth সাইন-ইন নিশ্চিত করা
     */
    public void ensureSignedIn(@Nullable AuthCallback callback) {
        if (auth.getCurrentUser() != null) {
            if (callback != null) callback.onComplete(true);
            return;
        }
        auth.signInAnonymously()
                .addOnSuccessListener(result -> {
                    Log.d(TAG, "Anonymous sign-in success");
                    if (callback != null) callback.onComplete(true);
                })
                .addOnFailureListener(e -> {
                    Log.e(TAG, "Anonymous sign-in failed: " + e.getMessage());
                    if (callback != null) callback.onComplete(false);
                });
    }

    /**
     * ৬-ডিজিট লিংক কোড linkCodes/{code} এ ভেরিফাই করে deviceId সেভ ও ডিভাইস রেজিস্টার করা
     */
    public void verifyAndLinkCode(@NonNull String code, @NonNull String deviceName, @NonNull LinkCallback callback) {
        DatabaseReference codeRef = rootRef.child("linkCodes").child(code);
        codeRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!snapshot.exists()) {
                    callback.onFailure("Invalid or expired link code");
                    return;
                }

                // linkCodes/{code} থেকে deviceId পড়া বা তৈরি করা
                String deviceId = null;
                if (snapshot.child("deviceId").exists()) {
                    deviceId = snapshot.child("deviceId").getValue(String.class);
                } else if (snapshot.getValue() instanceof String) {
                    deviceId = snapshot.getValue(String.class);
                }

                if (TextUtils.isEmpty(deviceId)) {
                    String uid = auth.getCurrentUser() != null ? auth.getCurrentUser().getUid() : code;
                    deviceId = "dev_" + uid.substring(0, Math.min(10, uid.length()));
                }

                final String finalDeviceId = deviceId;
                Map<String, Object> deviceMeta = new HashMap<>();
                deviceMeta.put("deviceName", deviceName);
                deviceMeta.put("linked", true);
                deviceMeta.put("lastSeen", ServerValue.TIMESTAMP);

                rootRef.child("devices").child(finalDeviceId).updateChildren(deviceMeta)
                        .addOnSuccessListener(unused -> {
                            // কোড ব্যবহার হয়েছে বলে মার্ক করা
                            Map<String, Object> codeUpdate = new HashMap<>();
                            codeUpdate.put("used", true);
                            codeUpdate.put("deviceId", finalDeviceId);
                            codeRef.updateChildren(codeUpdate);

                            callback.onSuccess(finalDeviceId);
                        })
                        .addOnFailureListener(e -> callback.onFailure("Failed to save device: " + e.getMessage()));
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                callback.onFailure("Database error: " + error.getMessage());
            }
        });
    }

    // ==================== READ LISTENERS ====================

    public void listenToSettings(@NonNull String deviceId, @NonNull ValueEventListener listener) {
        rootRef.child("settings").child(deviceId).addValueEventListener(listener);
    }

    public void removeSettingsListener(@NonNull String deviceId, @NonNull ValueEventListener listener) {
        rootRef.child("settings").child(deviceId).removeEventListener(listener);
    }

    public void listenToLockCommand(@NonNull String deviceId, @NonNull ValueEventListener listener) {
        rootRef.child("commands").child(deviceId).child("lock").addValueEventListener(listener);
    }

    public void removeLockListener(@NonNull String deviceId, @NonNull ValueEventListener listener) {
        rootRef.child("commands").child(deviceId).child("lock").removeEventListener(listener);
    }

    public void resetLockCommand(@NonNull String deviceId) {
        rootRef.child("commands").child(deviceId).child("lock").setValue(false);
    }

    // ==================== WRITE OPERATIONS ====================

    /**
     * ইনস্টল করা সব অ্যাপ Firebase-এ আপলোড: devices/{deviceId}/apps/{packageName} -> "App Name"
     */
    public void uploadInstalledApps(@NonNull String deviceId, @NonNull Map<String, String> apps) {
        Map<String, Object> sanitizedMap = new HashMap<>();
        for (Map.Entry<String, String> entry : apps.entrySet()) {
            sanitizedMap.put(sanitizePackageKey(entry.getKey()), entry.getValue());
        }
        rootRef.child("devices").child(deviceId).child("apps").setValue(sanitizedMap);
    }

    /**
     * নতুন অ্যাপ ইনস্টল হলে সিঙ্গেল অ্যাপ আপডেট করা
     */
    public void uploadSingleApp(@NonNull String deviceId, @NonNull String packageName, @NonNull String appName) {
        rootRef.child("devices").child(deviceId).child("apps")
                .child(sanitizePackageKey(packageName))
                .setValue(appName);
    }

    /**
     * প্রতিদিনের ব্যবহারের রিপোর্ট আপলোড: devices/{deviceId}/usage/{date}/{packageName} -> minutes
     */
    public void uploadUsageReport(@NonNull String deviceId, @NonNull String date, @NonNull Map<String, Long> usageMap) {
        Map<String, Object> sanitizedMap = new HashMap<>();
        for (Map.Entry<String, Long> entry : usageMap.entrySet()) {
            sanitizedMap.put(sanitizePackageKey(entry.getKey()), entry.getValue());
        }
        rootRef.child("devices").child(deviceId).child("usage").child(date).setValue(sanitizedMap);
    }

    /**
     * devices/{deviceId}/lastSeen -> timestamp আপডেট
     */
    public void updateLastSeen(@NonNull String deviceId) {
        rootRef.child("devices").child(deviceId).child("lastSeen").setValue(ServerValue.TIMESTAMP);
    }

    /**
     * প্যারেন্টের জন্য অ্যালার্ট পাঠানো: devices/{deviceId}/alerts/{alertId} -> {type, message, time}
     */
    public void sendAlert(@NonNull String deviceId, @NonNull String type, @NonNull String message) {
        if (TextUtils.isEmpty(deviceId)) return;
        DatabaseReference alertRef = rootRef.child("devices").child(deviceId).child("alerts").push();
        Map<String, Object> alertData = new HashMap<>();
        alertData.put("type", type);
        alertData.put("message", message);
        alertData.put("time", ServerValue.TIMESTAMP);
        alertRef.setValue(alertData);
    }

    /**
     * Firebase key-তে '.' অনুমোদিত নয়, তাই '_' দিয়ে প্রতিস্থাপন করা হয়
     */
    public static String sanitizePackageKey(@NonNull String packageName) {
        return packageName.replace(".", "_")
                .replace("#", "_")
                .replace("$", "_")
                .replace("[", "_")
                .replace("]", "_");
    }

    public static String unsanitizePackageKey(@NonNull String key) {
        if (key.contains("_dot_")) {
            return key.replace("_dot_", ".");
        } else if (key.contains(",")) {
            return key.replace(",", ".");
        } else if (!key.contains(".")) {
            return key.replace("_", ".");
        }
        return key;
    }
}
