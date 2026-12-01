package com.example.adminapp.activities;

import android.app.DatePickerDialog;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.adminapp.R;
import com.example.adminapp.adapters.YoutubeLogAdapter;
import com.example.adminapp.models.YoutubeLogItem;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class YoutubeMonitorActivity extends AppCompatActivity {

    public static final String EXTRA_DEVICE_ID = "extra_device_id";

    private String deviceId = "";
    private String selectedDate = "";

    private EditText etReelsQuotaInput;
    private TextView tvYtSelectedDate, tvNoYtLogs;
    private ProgressBar progressYt;
    private YoutubeLogAdapter adapter;

    private DatabaseReference quotaRef, ytRef;
    private ValueEventListener quotaListener, ytListener;
    private final Calendar calendar = Calendar.getInstance();
    private final SimpleDateFormat dateFormat = new SimpleDateFormat("yyyy-MM-dd", Locale.US);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_youtube_monitor);

        deviceId = getIntent().getStringExtra(EXTRA_DEVICE_ID);
        if (deviceId == null) deviceId = "";

        MaterialToolbar toolbar = findViewById(R.id.toolbarYoutube);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }
        toolbar.setNavigationOnClickListener(v -> finish());

        etReelsQuotaInput = findViewById(R.id.etReelsQuotaInput);
        etReelsQuotaInput.setHint("0 = Block Completely, or minutes");
        Button btnSaveReelsQuota = findViewById(R.id.btnSaveReelsQuota);
        tvYtSelectedDate = findViewById(R.id.tvYtSelectedDate);
        tvNoYtLogs = findViewById(R.id.tvNoYtLogs);
        progressYt = findViewById(R.id.progressYt);
        Button btnPickYtDate = findViewById(R.id.btnPickYtDate);
        RecyclerView recyclerYoutube = findViewById(R.id.recyclerYoutube);

        adapter = new YoutubeLogAdapter();
        recyclerYoutube.setLayoutManager(new LinearLayoutManager(this));
        recyclerYoutube.setAdapter(adapter);

        quotaRef = FirebaseDatabase.getInstance().getReference("settings")
                .child(deviceId).child("reelsQuotaMin");

        btnSaveReelsQuota.setOnClickListener(v -> {
            String val = etReelsQuotaInput.getText().toString().trim();
            if (!TextUtils.isEmpty(val)) {
                try {
                    int mins = Math.max(0, Integer.parseInt(val)); // 0 = সম্পূর্ণ ব্লক
                    quotaRef.setValue(mins);
                    String msg = (mins == 0) ? "Shorts/Reels blocked completely!" : "Shorts/Reels limit set to " + mins + " min/day";
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
                } catch (NumberFormatException ignored) {}
            }
        });

        selectedDate = dateFormat.format(new Date());
        tvYtSelectedDate.setText("Date: " + selectedDate);
        btnPickYtDate.setOnClickListener(v -> showDatePicker());

        listenToQuota();
        loadYoutubeForDate(selectedDate);
    }

    private void listenToQuota() {
        quotaListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                Object val = snapshot.getValue();
                if (val instanceof Number) {
                    etReelsQuotaInput.setText(String.valueOf(((Number) val).intValue()));
                } else {
                    etReelsQuotaInput.setText("0");
                }
            }
            @Override public void onCancelled(@NonNull DatabaseError error) {}
        };
        quotaRef.addValueEventListener(quotaListener);
    }

    private void showDatePicker() {
        new DatePickerDialog(this, (view, year, month, dayOfMonth) -> {
            calendar.set(year, month, dayOfMonth);
            selectedDate = dateFormat.format(calendar.getTime());
            tvYtSelectedDate.setText("Date: " + selectedDate);
            loadYoutubeForDate(selectedDate);
        }, calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH), calendar.get(Calendar.DAY_OF_MONTH)).show();
    }

    private void loadYoutubeForDate(String date) {
        if (ytRef != null && ytListener != null) {
            ytRef.removeEventListener(ytListener);
        }
        progressYt.setVisibility(View.VISIBLE);
        tvNoYtLogs.setVisibility(View.GONE);

        ytRef = FirebaseDatabase.getInstance().getReference("devices")
                .child(deviceId).child("youtubeHistory").child(date);

        ytListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                progressYt.setVisibility(View.GONE);
                List<YoutubeLogItem> list = new ArrayList<>();
                for (DataSnapshot c : snapshot.getChildren()) {
                    YoutubeLogItem item = c.getValue(YoutubeLogItem.class);
                    if (item != null) {
                        item.setId(c.getKey());
                        list.add(item);
                    }
                }
                Collections.sort(list, (a, b) -> Long.compare(b.getTimestamp(), a.getTimestamp()));
                tvNoYtLogs.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
                adapter.setLogs(list);
            }
            @Override public void onCancelled(@NonNull DatabaseError error) {
                progressYt.setVisibility(View.GONE);
            }
        };
        ytRef.addValueEventListener(ytListener);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (quotaRef != null && quotaListener != null) quotaRef.removeEventListener(quotaListener);
        if (ytRef != null && ytListener != null) ytRef.removeEventListener(ytListener);
    }
}
