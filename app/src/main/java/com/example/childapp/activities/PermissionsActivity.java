package com.example.childapp.activities;

import android.Manifest;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.widget.ImageView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;

import com.example.childapp.R;
import com.example.childapp.receivers.MyDeviceAdminReceiver;
import com.example.childapp.utils.PermissionHelper;
import com.example.childapp.utils.PrefsHelper;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;

public class PermissionsActivity extends AppCompatActivity {

    private ImageView ivStatusAccessibility, ivStatusUsageAccess, ivStatusDeviceAdmin, ivStatusNotification;
    private MaterialButton btnContinue;
    private PrefsHelper prefsHelper;

    private final ActivityResultLauncher<String> notificationLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                updatePermissionUI();
                if (!granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    Intent intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                    intent.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
                    startActivity(intent);
                }
            });

    private final ActivityResultLauncher<Intent> deviceAdminLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> updatePermissionUI());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_permissions);
        prefsHelper = new PrefsHelper(this);

        MaterialCardView cardAccessibility = findViewById(R.id.cardAccessibility);
        MaterialCardView cardUsageAccess = findViewById(R.id.cardUsageAccess);
        MaterialCardView cardDeviceAdmin = findViewById(R.id.cardDeviceAdmin);
        MaterialCardView cardNotification = findViewById(R.id.cardNotification);

        ivStatusAccessibility = findViewById(R.id.ivStatusAccessibility);
        ivStatusUsageAccess = findViewById(R.id.ivStatusUsageAccess);
        ivStatusDeviceAdmin = findViewById(R.id.ivStatusDeviceAdmin);
        ivStatusNotification = findViewById(R.id.ivStatusNotification);
        btnContinue = findViewById(R.id.btnContinue);

        cardAccessibility.setOnClickListener(v -> {
            Toast.makeText(this, R.string.perm_accessibility_hint, Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        });

        cardUsageAccess.setOnClickListener(v -> {
            Intent intent = new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS);
            try {
                intent.setData(Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
            }
        });

        cardDeviceAdmin.setOnClickListener(v -> {
            if (PermissionHelper.isDeviceAdminActive(this)) {
                Toast.makeText(this, R.string.perm_already_granted, Toast.LENGTH_SHORT).show();
                return;
            }
            Intent intent = new Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN);
            intent.putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, MyDeviceAdminReceiver.getComponentName(this));
            intent.putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, getString(R.string.device_admin_description));
            deviceAdminLauncher.launch(intent);
        });

        cardNotification.setOnClickListener(v -> {
            // যদি নোটিফিকেশন লিসেনার অন না থাকে, তবে লিসেনার সেটিংস ওপেন করবে
            if (!isNotificationListenerEnabled()) {
                requestNotificationListenerPermission();
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !PermissionHelper.hasNotificationPermission(this)) {
                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
            } else {
                Toast.makeText(this, R.string.perm_already_granted, Toast.LENGTH_SHORT).show();
            }
        });

        btnContinue.setOnClickListener(v -> {
            Class<?> next = prefsHelper.isDeviceLinked() ? DashboardActivity.class : LinkDeviceActivity.class;
            startActivity(new Intent(this, next));
            finish();
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        updatePermissionUI();
    }

    private void updatePermissionUI() {
        boolean acc = PermissionHelper.isAccessibilityServiceEnabled(this);
        boolean usage = PermissionHelper.hasUsageStatsPermission(this);
        boolean admin = PermissionHelper.isDeviceAdminActive(this);
        boolean notif = PermissionHelper.hasNotificationPermission(this) && isNotificationListenerEnabled();

        ivStatusAccessibility.setImageResource(acc ? R.drawable.ic_check_circle : R.drawable.ic_cancel_circle);
        ivStatusUsageAccess.setImageResource(usage ? R.drawable.ic_check_circle : R.drawable.ic_cancel_circle);
        ivStatusDeviceAdmin.setImageResource(admin ? R.drawable.ic_check_circle : R.drawable.ic_cancel_circle);
        ivStatusNotification.setImageResource(notif ? R.drawable.ic_check_circle : R.drawable.ic_cancel_circle);

        btnContinue.setEnabled(acc && usage && admin && notif);
    }

    private boolean isNotificationListenerEnabled() {
        String pkgName = getPackageName();
        final String flat = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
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

    private void requestNotificationListenerPermission() {
        Toast.makeText(this, "Please enable notification access for Child Guard", Toast.LENGTH_LONG).show();
        Intent intent = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
        startActivity(intent);
    }
}