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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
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

    public void ensureSignedIn(@Nullable AuthCallback callback) {
        if (auth.getCurrentUser() != null) {
            if (callback != null) callback.onComplete(true);
            return;
        }
        auth.signInAnonymously()
                .addOnSuccessListener(result -> {
                    if (callback != null) callback.onComplete(true);
                })
                .addOnFailureListener(e -> {
                    Log.e(TAG, "Anonymous sign-in failed: " + e.getMessage());
                    if (callback != null) callback.onComplete(false);
                });
    }

    public void verifyAndLinkCode(@NonNull String code, @NonNull String deviceName, @NonNull LinkCallback callback) {
        DatabaseReference codeRef = rootRef.child("linkCodes").child(code);
        codeRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!snapshot.exists()) {
                    callback.onFailure("Invalid or expired link code");
                    return;
                }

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
                            Map<String, Object> codeUpdate = new HashMap<>();
                            codeUpdate.put("used", true);
                            codeUpdate.put("deviceId", finalDeviceId);
                            codeRef.updateChildren(codeUpdate);
                            callback.onSuccess(finalDeviceId);
                        })
                        .addOnFailureListener(e -> callback.onFailure("Failed: " + e.getMessage()));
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

    public void uploadInstalledApps(@NonNull String deviceId, @NonNull Map<String, String> apps) {
        Map<String, Object> sanitizedMap = new HashMap<>();
        for (Map.Entry<String, String> entry : apps.entrySet()) {
            sanitizedMap.put(sanitizePackageKey(entry.getKey()), entry.getValue());
        }
        rootRef.child("devices").child(deviceId).child("apps").setValue(sanitizedMap);
    }

    public void uploadSingleApp(@NonNull String deviceId, @NonNull String packageName, @NonNull String appName) {
        rootRef.child("devices").child(deviceId).child("apps")
                .child(sanitizePackageKey(packageName))
                .setValue(appName);
    }

    public void uploadUsageReport(@NonNull String deviceId, @NonNull String date, @NonNull Map<String, Long> usageMap) {
        Map<String, Object> sanitizedMap = new HashMap<>();
        for (Map.Entry<String, Long> entry : usageMap.entrySet()) {
            sanitizedMap.put(sanitizePackageKey(entry.getKey()), entry.getValue());
        }
        rootRef.child("devices").child(deviceId).child("usage").child(date).setValue(sanitizedMap);
    }

    public void updateLastSeen(@NonNull String deviceId) {
        rootRef.child("devices").child(deviceId).child("lastSeen").setValue(ServerValue.TIMESTAMP);
    }

    public void sendAlert(@NonNull String deviceId, @NonNull String type, @NonNull String message) {
        if (TextUtils.isEmpty(deviceId)) return;
        DatabaseReference alertRef = rootRef.child("devices").child(deviceId).child("alerts").push();
        Map<String, Object> alertData = new HashMap<>();
        alertData.put("type", type);
        alertData.put("message", message);
        alertData.put("time", ServerValue.TIMESTAMP);
        alertRef.setValue(alertData);
    }

    // ==================== PHASE 1 PRO FEATURES ====================

    /**
     * শিশু ব্লক স্ক্রিন থেকে +১৫ মিনিট আনলক অনুরোধ পাঠালে requests/{deviceId} এ সেভ করা
     */
    public void sendTimeRequest(@NonNull String deviceId, @NonNull String packageName,
                                @NonNull String appName, @NonNull String reason) {
        if (TextUtils.isEmpty(deviceId)) return;
        DatabaseReference reqRef = rootRef.child("requests").child(deviceId).push();
        Map<String, Object> data = new HashMap<>();
        data.put("packageName", packageName);
        data.put("appName", appName);
        data.put("reason", reason);
        data.put("minutes", 15);
        data.put("status", "PENDING");
        data.put("time", ServerValue.TIMESTAMP);
        reqRef.setValue(data);

        sendAlert(deviceId, "TIME_REQUEST",
                "শিশু " + (TextUtils.isEmpty(appName) ? "ফোন" : appName) + "-এর জন্য +১৫ মিনিট সময় চেয়েছে।");
    }

    public void listenToTimeRequests(@NonNull String deviceId, @NonNull ValueEventListener listener) {
        rootRef.child("requests").child(deviceId).addValueEventListener(listener);
    }

    public void removeTimeRequestsListener(@NonNull String deviceId, @NonNull ValueEventListener listener) {
        rootRef.child("requests").child(deviceId).removeEventListener(listener);
    }

    public void markRequestConsumed(@NonNull String deviceId, @NonNull String requestId) {
        rootRef.child("requests").child(deviceId).child(requestId).child("status").setValue("CONSUMED");
    }

    /**
     * নতুন অ্যাপ অটো-লক চালু থাকলে Firebase-এর blockedApps তালিকায় নতুন অ্যাপ যোগ করা
     */
    public void autoAddBlockedApp(@NonNull String deviceId, @NonNull String packageName) {
        DatabaseReference blockedRef = rootRef.child("settings").child(deviceId).child("blockedApps");
        blockedRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                List<String> list = new ArrayList<>();
                for (DataSnapshot c : snapshot.getChildren()) {
                    Object v = c.getValue();
                    if (v instanceof String) {
                        list.add((String) v);
                    } else if (v instanceof Boolean && Boolean.TRUE.equals(v) && c.getKey() != null) {
                        list.add(unsanitizePackageKey(c.getKey()));
                    }
                }
                if (!list.contains(packageName)) {
                    list.add(packageName);
                    blockedRef.setValue(list);
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {}
        });
    }

    /**
     * Tamper & Security Audit Log সংরক্ষণ ও প্যারেন্টকে অ্যালার্ট পাঠানো
     */
    public void logTamperAudit(@NonNull String deviceId, @NonNull String eventType, @NonNull String details) {
        if (TextUtils.isEmpty(deviceId)) return;
        DatabaseReference logRef = rootRef.child("devices").child(deviceId).child("auditLog").push();
        Map<String, Object> entry = new HashMap<>();
        entry.put("type", eventType);
        entry.put("details", details);
        entry.put("time", ServerValue.TIMESTAMP);
        logRef.setValue(entry);

        sendAlert(deviceId, eventType, details);
    }

    public static String sanitizePackageKey(@NonNull String packageName) {
        return packageName.replace(".", "_")
                .replace("#", "_")
                .replace("$", "_")
                .replace("[", "_")
                .replace("]", "_");
    }

    public static String unsanitizePackageKey(@NonNull String key) {
        if (key.contains("_dot_")) return key.replace("_dot_", ".");
        if (key.contains(",")) return key.replace(",", ".");
        if (!key.contains(".")) return key.replace("_", ".");
        return key;
    }
}