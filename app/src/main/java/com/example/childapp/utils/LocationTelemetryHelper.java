package com.example.childapp.utils;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;

/**
 * ডিভাইসের Battery %, Charging, Network টাইপ ও GPS লোকেশন বের করার হেল্পার
 */
public class LocationTelemetryHelper {

    public interface LocationCallback {
        void onLocationReady(double lat, double lng, float accuracy);
    }

    public static int getBatteryPercent(@NonNull Context context) {
        Intent status = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (status == null) return -1;
        int level = status.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = status.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        if (level < 0 || scale <= 0) return -1;
        return Math.round((level * 100f) / scale);
    }

    public static boolean isCharging(@NonNull Context context) {
        Intent status = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (status == null) return false;
        int plugged = status.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
        return plugged != 0;
    }

    public static String getNetworkType(@NonNull Context context) {
        ConnectivityManager cm = (ConnectivityManager)
                context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return "Unknown";
        Network active = cm.getActiveNetwork();
        if (active == null) return "Offline";
        NetworkCapabilities caps = cm.getNetworkCapabilities(active);
        if (caps == null) return "Offline";
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "Wi-Fi";
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return "Mobile Data";
        return "Online";
    }

    public static boolean hasLocationPermission(@NonNull Context context) {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED
                || ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    @SuppressLint("MissingPermission")
    public static void fetchCurrentLocation(@NonNull Context context, @NonNull LocationCallback callback) {
        if (!hasLocationPermission(context)) return;

        LocationManager lm = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        if (lm == null) return;

        // ১. দ্রুত লাস্ট জানা লোকেশন চেক করা
        Location best = null;
        for (String provider : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
            try {
                if (lm.isProviderEnabled(provider)) {
                    Location loc = lm.getLastKnownLocation(provider);
                    if (loc != null && (best == null || loc.getTime() > best.getTime())) {
                        best = loc;
                    }
                }
            } catch (Exception ignored) {}
        }

        if (best != null && (System.currentTimeMillis() - best.getTime()) < 2 * 60_000L) {
            callback.onLocationReady(best.getLatitude(), best.getLongitude(), best.getAccuracy());
            return;
        }

        // ২. ফ্রেশ লোকেশন আপডেট রিকোয়েস্ট করা
        String provider = lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
                ? LocationManager.GPS_PROVIDER : LocationManager.NETWORK_PROVIDER;

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                lm.getCurrentLocation(provider, null, context.getMainExecutor(), loc -> {
                    if (loc != null) {
                        callback.onLocationReady(loc.getLatitude(), loc.getLongitude(), loc.getAccuracy());
                    }
                });
            } else {
                lm.requestSingleUpdate(provider, new LocationListener() {
                    @Override public void onLocationChanged(@NonNull Location loc) {
                        callback.onLocationReady(loc.getLatitude(), loc.getLongitude(), loc.getAccuracy());
                    }
                    @Override public void onStatusChanged(String p, int s, Bundle e) {}
                    @Override public void onProviderEnabled(@NonNull String p) {}
                    @Override public void onProviderDisabled(@NonNull String p) {}
                }, Looper.getMainLooper());
            }
        } catch (Exception ignored) {
            if (best != null) {
                callback.onLocationReady(best.getLatitude(), best.getLongitude(), best.getAccuracy());
            }
        }
    }

    public static float distanceMeters(double lat1, double lng1, double lat2, double lng2) {
        float[] results = new float[1];
        Location.distanceBetween(lat1, lng1, lat2, lng2, results);
        return results[0];
    }
}
