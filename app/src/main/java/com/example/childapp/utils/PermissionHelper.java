package com.example.childapp.utils;

import android.app.AppOpsManager;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.os.Process;
import android.provider.Settings;
import android.text.TextUtils;

import androidx.annotation.NonNull;

import com.example.childapp.receivers.MyDeviceAdminReceiver;
import com.example.childapp.services.AppBlockService;

public class PermissionHelper {

    public static boolean isAccessibilityServiceEnabled(@NonNull Context context) {
        ComponentName expectedComponent = new ComponentName(context, AppBlockService.class);
        String fullName = expectedComponent.flattenToString();
        String shortName = expectedComponent.flattenToShortString();

        String enabledServices = Settings.Secure.getString(
                context.getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        );

        if (TextUtils.isEmpty(enabledServices)) {
            return false;
        }

        TextUtils.SimpleStringSplitter splitter = new TextUtils.SimpleStringSplitter(':');
        splitter.setString(enabledServices);
        while (splitter.hasNext()) {
            String service = splitter.next();
            if (service.equalsIgnoreCase(fullName) || service.equalsIgnoreCase(shortName)) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasUsageStatsPermission(@NonNull Context context) {
        AppOpsManager appOps = (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
        if (appOps == null) return false;

        int mode;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            mode = appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.getPackageName()
            );
        } else {
            mode = appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.getPackageName()
            );
        }
        return mode == AppOpsManager.MODE_ALLOWED;
    }

    public static boolean isDeviceAdminActive(@NonNull Context context) {
        DevicePolicyManager dpm = (DevicePolicyManager)
                context.getSystemService(Context.DEVICE_POLICY_SERVICE);
        if (dpm == null) return false;
        return dpm.isAdminActive(MyDeviceAdminReceiver.getComponentName(context));
    }

    public static boolean hasNotificationPermission(@NonNull Context context) {
        String pkgName = context.getPackageName();
        final String flat = Settings.Secure.getString(context.getContentResolver(), "enabled_notification_listeners");
        if (!TextUtils.isEmpty(flat)) {
            final String[] names = flat.split(":");
            for (String name : names) {
                final ComponentName cn = ComponentName.unflattenFromString(name);
                if (cn != null && TextUtils.equals(pkgName, cn.getPackageName())) {
                    return true;
                }
            }
        }
        return false;
    }

    public static boolean hasAllPermissions(@NonNull Context context) {
        return isAccessibilityServiceEnabled(context)
                && hasUsageStatsPermission(context)
                && isDeviceAdminActive(context)
                && hasNotificationPermission(context);
    }
}