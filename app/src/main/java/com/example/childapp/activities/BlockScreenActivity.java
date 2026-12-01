package com.example.childapp.activities;

import android.animation.ObjectAnimator;
import android.content.Intent;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;

import com.example.childapp.R;
import com.example.childapp.services.AppBlockService;
import com.example.childapp.utils.AppInfoHelper;
import com.example.childapp.utils.FirebaseHelper;
import com.example.childapp.utils.PrefsHelper;
import com.google.android.material.button.MaterialButton;

public class BlockScreenActivity extends AppCompatActivity {

    private TextView tvBlockTitle, tvBlockSubtitle, tvPinError;
    private LinearLayout pinDotsContainer;
    private MaterialButton btnRequestTime;
    private final View[] pinDots = new View[4];

    private final StringBuilder enteredPin = new StringBuilder();
    private PrefsHelper prefsHelper;
    private FirebaseHelper firebaseHelper;
    private String blockedPackage = "";
    private String blockReason = AppBlockService.REASON_APP_BLOCKED;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_block_screen);

        prefsHelper = new PrefsHelper(this);
        firebaseHelper = new FirebaseHelper(this);

        tvBlockTitle = findViewById(R.id.tvBlockTitle);
        tvBlockSubtitle = findViewById(R.id.tvBlockSubtitle);
        tvPinError = findViewById(R.id.tvPinError);
        pinDotsContainer = findViewById(R.id.pinDotsContainer);
        btnRequestTime = findViewById(R.id.btnRequestTime);

        pinDots[0] = findViewById(R.id.dot1);
        pinDots[1] = findViewById(R.id.dot2);
        pinDots[2] = findViewById(R.id.dot3);
        pinDots[3] = findViewById(R.id.dot4);

        handleIntent(getIntent());
        setupNumericKeypad();

        btnRequestTime.setOnClickListener(v -> {
            if (!prefsHelper.isDeviceLinked()) return;
            String pkg = blockedPackage != null ? blockedPackage : "";
            String appName = !TextUtils.isEmpty(pkg) ? AppInfoHelper.getAppName(this, pkg) : "";
            btnRequestTime.setEnabled(false);
            firebaseHelper.ensureSignedIn(ok -> {
                if (ok) {
                    firebaseHelper.sendTimeRequest(prefsHelper.getDeviceId(), pkg, appName, blockReason);
                    Toast.makeText(this, R.string.msg_request_sent, Toast.LENGTH_SHORT).show();
                }
            });
        });

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                Intent homeIntent = new Intent(Intent.ACTION_MAIN);
                homeIntent.addCategory(Intent.CATEGORY_HOME);
                homeIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(homeIntent);
            }
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
        clearPinInput();
        btnRequestTime.setEnabled(true);
    }

    private void handleIntent(Intent intent) {
        if (intent == null) return;
        blockedPackage = intent.getStringExtra(AppBlockService.EXTRA_BLOCKED_PACKAGE);
        String reason = intent.getStringExtra(AppBlockService.EXTRA_BLOCK_REASON);
        if (!TextUtils.isEmpty(reason)) blockReason = reason;

        String appName = !TextUtils.isEmpty(blockedPackage)
                ? AppInfoHelper.getAppName(this, blockedPackage) : "";

        if (AppBlockService.REASON_SLEEP_SCHEDULE.equals(blockReason)) {
            tvBlockTitle.setText(R.string.block_title_sleep);
            tvBlockSubtitle.setText(R.string.block_desc_sleep);
        } else if (AppBlockService.REASON_DAILY_LIMIT.equals(blockReason)) {
            tvBlockTitle.setText(R.string.block_title_limit);
            tvBlockSubtitle.setText(R.string.block_desc_limit);
        } else if (AppBlockService.REASON_APP_TIME_LIMIT.equals(blockReason)) {
            tvBlockTitle.setText(R.string.block_title_app_limit);
            tvBlockSubtitle.setText(getString(R.string.block_desc_app_limit, appName));
        } else if (AppBlockService.REASON_TAMPER_GUARD.equals(blockReason)) {
            tvBlockTitle.setText(R.string.block_title_tamper);
            tvBlockSubtitle.setText(R.string.block_desc_tamper);
            btnRequestTime.setVisibility(View.GONE);
        } else {
            tvBlockTitle.setText(R.string.block_title_app);
            tvBlockSubtitle.setText(TextUtils.isEmpty(appName)
                    ? getString(R.string.block_desc_app_generic)
                    : getString(R.string.block_desc_app_named, appName));
        }
    }

    private void setupNumericKeypad() {
        int[] keyIds = {
                R.id.btnKey0, R.id.btnKey1, R.id.btnKey2, R.id.btnKey3, R.id.btnKey4,
                R.id.btnKey5, R.id.btnKey6, R.id.btnKey7, R.id.btnKey8, R.id.btnKey9
        };
        for (int i = 0; i < keyIds.length; i++) {
            final String digit = String.valueOf(i);
            MaterialButton btn = findViewById(keyIds[i]);
            btn.setOnClickListener(v -> onDigitPressed(digit));
        }
        MaterialButton btnBackspace = findViewById(R.id.btnKeyBackspace);
        btnBackspace.setOnClickListener(v -> onBackspacePressed());
    }

    private void onDigitPressed(String digit) {
        if (enteredPin.length() >= 4) return;
        tvPinError.setVisibility(View.INVISIBLE);
        enteredPin.append(digit);
        updateDotsUI();
        if (enteredPin.length() == 4) verifyPin();
    }

    private void onBackspacePressed() {
        if (enteredPin.length() > 0) {
            enteredPin.deleteCharAt(enteredPin.length() - 1);
            updateDotsUI();
        }
    }

    private void updateDotsUI() {
        int len = enteredPin.length();
        for (int i = 0; i < 4; i++) {
            pinDots[i].setBackgroundResource(
                    i < len ? R.drawable.bg_pin_dot_filled : R.drawable.bg_pin_dot_empty);
        }
    }

    private void verifyPin() {
        if (enteredPin.toString().equals(prefsHelper.getParentPin())) {
            prefsHelper.resetWrongPinCount();
            String target = (AppBlockService.REASON_APP_BLOCKED.equals(blockReason)
                    || AppBlockService.REASON_APP_TIME_LIMIT.equals(blockReason))
                    ? blockedPackage : PrefsHelper.BYPASS_GLOBAL;
            prefsHelper.grantPinBypass(target, 5 * 60 * 1000L);
            Toast.makeText(this, R.string.msg_pin_bypass_granted, Toast.LENGTH_SHORT).show();
            finish();
        } else {
            int wrongCount = prefsHelper.incrementWrongPinCount();
            if (wrongCount >= 3 && prefsHelper.isDeviceLinked()) {
                prefsHelper.resetWrongPinCount();
                firebaseHelper.logTamperAudit(prefsHelper.getDeviceId(),
                        "TAMPER_WRONG_PIN", "শিশুর ফোনে পরপর ৩ বার ভুল PIN দেওয়া হয়েছে!");
            }
            tvPinError.setVisibility(View.VISIBLE);
            ObjectAnimator.ofFloat(pinDotsContainer, "translationX",
                    0f, 25f, -25f, 25f, -25f, 15f, -15f, 6f, -6f, 0f)
                    .setDuration(450).start();
            pinDotsContainer.postDelayed(this::clearPinInput, 350);
        }
    }

    private void clearPinInput() {
        enteredPin.setLength(0);
        updateDotsUI();
    }
}