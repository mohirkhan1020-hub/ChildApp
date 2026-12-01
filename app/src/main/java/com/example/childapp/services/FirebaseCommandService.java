package com.example.childapp.services;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

import com.example.childapp.R;
import com.example.childapp.activities.DashboardActivity;
import com.example.childapp.models.Command;
import com.example.childapp.receivers.MyDeviceAdminReceiver;
import com.example.childapp.utils.FirebaseHelper;
import com.example.childapp.utils.PrefsHelper;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.ValueEventListener;

/**
 * Foreground Service:
 * - ব্যাকগ্রাউন্ডে সবসময় সক্রিয় থাকে
 * - commands/{deviceId}/lock শুনে DevicePolicyManager.lockNow() দিয়ে ফোন লক করে
 * - প্রতি ২ মিনিটে lastSeen আপডেট করে
 */
public class FirebaseCommandService extends Service {

    private static final String TAG = "FirebaseCommandService";
    private static final String CHANNEL_ID = "child_protection_channel";
    private static final int NOTIFICATION_ID = 1001;
    private static final long HEARTBEAT_INTERVAL_MS = 2 * 60 * 1000L;

    private PrefsHelper prefsHelper;
    private FirebaseHelper firebaseHelper;
    private DevicePolicyManager devicePolicyManager;
    private ComponentName adminComponent;

    private ValueEventListener lockCommandListener;
    private final Handler heartbeatHandler = new Handler(Looper.getMainLooper());
    private boolean isListenerAttached = false;

    public static void startService(@NonNull Context context) {
        Intent intent = new Intent(context.getApplicationContext(), FirebaseCommandService.class);
        ContextCompat.startForegroundService(context.getApplicationContext(), intent);
    }

    private final Runnable heartbeatRunnable = new Runnable() {
        @Override
        public void run() {
            if (prefsHelper != null && prefsHelper.isDeviceLinked()) {
                firebaseHelper.updateLastSeen(prefsHelper.getDeviceId());
                prefsHelper.setLastSyncTime(System.currentTimeMillis());
            }
            heartbeatHandler.postDelayed(this, HEARTBEAT_INTERVAL_MS);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        prefsHelper = new PrefsHelper(this);
        firebaseHelper = new FirebaseHelper(this);
        devicePolicyManager = (DevicePolicyManager) getSystemService(Context.DEVICE_POLICY_SERVICE);
        adminComponent = MyDeviceAdminReceiver.getComponentName(this);

        createNotificationChannel();
        startAsForeground();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startAsForeground();

        firebaseHelper.ensureSignedIn(success -> {
            if (success && prefsHelper.isDeviceLinked()) {
                attachLockListener();
                firebaseHelper.updateLastSeen(prefsHelper.getDeviceId());
            }
        });

        heartbeatHandler.removeCallbacks(heartbeatRunnable);
        heartbeatHandler.postDelayed(heartbeatRunnable, HEARTBEAT_INTERVAL_MS);

        return START_STICKY;
    }

    private void startAsForeground() {
        Intent openIntent = new Intent(this, DashboardActivity.class);
        PendingIntent pendingIntent = PendingIntent.getActivity(
                this, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Notification notification = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.foreground_service_text))
                .setSmallIcon(R.drawable.ic_shield_lock)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(pendingIntent)
                .build();

        int serviceType = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                ? ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                : 0;
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, serviceType);
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.notification_channel_name),
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription(getString(R.string.notification_channel_desc));
            channel.setShowBadge(false);
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) {
                manager.createNotificationChannel(channel);
            }
        }
    }

    private void attachLockListener() {
        String deviceId = prefsHelper.getDeviceId();
        if (TextUtils.isEmpty(deviceId) || isListenerAttached) return;

        lockCommandListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!snapshot.exists()) return;

                boolean shouldLock = false;
                Object value = snapshot.getValue();
                if (value instanceof Boolean) {
                    shouldLock = (Boolean) value;
                } else {
                    Command cmd = snapshot.getValue(Command.class);
                    if (cmd != null && cmd.isActive()) {
                        shouldLock = true;
                    }
                }

                if (shouldLock) {
                    executeRemoteLock(deviceId);
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.e(TAG, "Lock command listener error: " + error.getMessage());
            }
        };

        firebaseHelper.listenToLockCommand(deviceId, lockCommandListener);
        isListenerAttached = true;
    }

    private void executeRemoteLock(String deviceId) {
        if (devicePolicyManager != null && devicePolicyManager.isAdminActive(adminComponent)) {
            try {
                devicePolicyManager.lockNow();
                Log.d(TAG, "Device locked remotely");
            } catch (SecurityException e) {
                Log.e(TAG, "lockNow failed: " + e.getMessage());
            }
        } else {
            firebaseHelper.sendAlert(
                    deviceId,
                    "LOCK_FAILED",
                    "Device Admin চালু না থাকায় রিমোট লক করা যায়নি।"
            );
        }
        firebaseHelper.resetLockCommand(deviceId);
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (prefsHelper != null && prefsHelper.isDeviceLinked()) {
            startService(getApplicationContext());
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        heartbeatHandler.removeCallbacks(heartbeatRunnable);
        if (prefsHelper != null && prefsHelper.isDeviceLinked()) {
            String deviceId = prefsHelper.getDeviceId();
            if (lockCommandListener != null) {
                firebaseHelper.removeLockListener(deviceId, lockCommandListener);
                isListenerAttached = false;
            }
            firebaseHelper.sendAlert(
                    deviceId,
                    "COMMAND_SERVICE_STOPPED",
                    "শিশুর ফোনে ব্যাকগ্রাউন্ড মনিটরিং সার্ভিস বন্ধ হয়েছে।"
            );
        }
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
