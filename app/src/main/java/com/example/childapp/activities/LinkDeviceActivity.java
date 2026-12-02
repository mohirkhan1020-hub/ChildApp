package com.example.childapp.activities;

import android.content.Intent;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.example.childapp.R;
import com.example.childapp.services.FirebaseCommandService;
import com.example.childapp.utils.AppInfoHelper;
import com.example.childapp.utils.FirebaseHelper;
import com.example.childapp.utils.PrefsHelper;
import com.example.childapp.workers.ReportUploadWorker;
import com.example.childapp.workers.TimeLimitWorker;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.util.Map;

public class LinkDeviceActivity extends AppCompatActivity {

    public static final String ACTION_DEVICE_LINKED = "com.example.childapp.ACTION_DEVICE_LINKED";

    private TextInputLayout tilLinkCode;
    private TextInputEditText etLinkCode;
    private MaterialButton btnLinkDevice;
    private ProgressBar progressLinking;

    private PrefsHelper prefsHelper;
    private FirebaseHelper firebaseHelper;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_link_device);

        prefsHelper = new PrefsHelper(this);
        firebaseHelper = new FirebaseHelper(this);

        // যদি আগে থেকেই লিংক করা থাকে, সরাসরি Dashboard-এ নিয়ে যাবে
        if (prefsHelper.isDeviceLinked()) {
            openDashboardAndClearStack();
            return;
        }

        tilLinkCode = findViewById(R.id.tilLinkCode);
        etLinkCode = findViewById(R.id.etLinkCode);
        btnLinkDevice = findViewById(R.id.btnLinkDevice);
        progressLinking = findViewById(R.id.progressLinking);

        btnLinkDevice.setOnClickListener(v -> attemptLink());
    }

    private void attemptLink() {
        tilLinkCode.setError(null);
        String code = etLinkCode.getText() != null ? etLinkCode.getText().toString().trim() : "";

        if (TextUtils.isEmpty(code) || code.length() != 6) {
            tilLinkCode.setError(getString(R.string.error_invalid_code_format));
            return;
        }

        setLoading(true);
        firebaseHelper.ensureSignedIn(authSuccess -> {
            if (!authSuccess) {
                setLoading(false);
                Toast.makeText(this, R.string.error_auth_failed, Toast.LENGTH_LONG).show();
                return;
            }

            firebaseHelper.verifyAndLinkCode(code, AppInfoHelper.getDeviceName(), new FirebaseHelper.LinkCallback() {
                @Override
                public void onSuccess(String deviceId) {
                    // ডিস্কে সাথে সাথে সেভ নিশ্চিত করা (.commit() দিয়ে)
                    prefsHelper.setDeviceId(deviceId);
                    prefsHelper.setOnboardingDone(true);
                    prefsHelper.setLastSyncTime(System.currentTimeMillis());

                    // ইনস্টল করা অ্যাপগুলো ব্যাকগ্রাউন্ডে আপলোড করা
                    new Thread(() -> {
                        Map<String, String> apps = AppInfoHelper.getInstalledApps(LinkDeviceActivity.this);
                        firebaseHelper.uploadInstalledApps(deviceId, apps);
                    }).start();

                    // AppBlockService-কে সাথে সাথে জানানো যাতে সব লিসেনার যুক্ত হয়
                    Intent linkedIntent = new Intent(ACTION_DEVICE_LINKED);
                    linkedIntent.setPackage(getPackageName());
                    sendBroadcast(linkedIntent);

                    // কমান্ড সার্ভিস ও ওয়ার্কার চালু করা
                    FirebaseCommandService.startService(LinkDeviceActivity.this);
                    TimeLimitWorker.schedule(LinkDeviceActivity.this);
                    ReportUploadWorker.schedule(LinkDeviceActivity.this);

                    setLoading(false);
                    Toast.makeText(LinkDeviceActivity.this, R.string.msg_link_success, Toast.LENGTH_SHORT).show();
                    openDashboardAndClearStack();
                }

                @Override
                public void onFailure(String errorMessage) {
                    setLoading(false);
                    tilLinkCode.setError(errorMessage);
                }
            });
        });
    }

    private void openDashboardAndClearStack() {
        Intent intent = new Intent(LinkDeviceActivity.this, DashboardActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(intent);
        finish();
    }

    private void setLoading(boolean loading) {
        progressLinking.setVisibility(loading ? View.VISIBLE : View.GONE);
        btnLinkDevice.setEnabled(!loading);
        etLinkCode.setEnabled(!loading);
    }
}