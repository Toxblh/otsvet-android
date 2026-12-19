// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

/**
 * While a call's voice is on a computer: a notification with "Take on the phone", and the phone held to the ear
 * (the proximity sensor going from far to near while the screen is on) as the same. Either calls {@link
 * VoiceLink.ToPhone} once; {@link #end} takes both away.
 */
final class VoiceHandback {
    private static final String CHANNEL = "voice";
    private static final int ID = 47;
    private static final String ACTION = "ru.toxblh.otsvet.VOICE_TO_PHONE";
    /** Far this long before near counts: a phone just put down or picked up does not flicker it back. */
    private static final long FAR_MS = 1000;

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile VoiceLink.ToPhone toPhone = how -> { };
    private boolean on;
    private boolean done;
    private long farSince = -1;
    /** The screen was on when the phone was last far: in a pocket it is off, and near then is no ear. */
    private boolean farLit;
    private SensorManager sensors;
    private BroadcastReceiver receiver;

    private final SensorEventListener near = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent e) {
            boolean isNear = e.values[0] < Math.min(5f, e.sensor.getMaximumRange());
            long now = SystemClock.elapsedRealtime();
            PowerManager pm = context.getSystemService(PowerManager.class);
            boolean lit = pm != null && pm.isInteractive();
            if (!isNear) {
                if (farSince < 0) farSince = now;
                farLit = lit;
                return;
            }
            boolean wasFar = farSince >= 0 && now - farSince >= FAR_MS;
            farSince = -1;
            if (wasFar && (farLit || lit)) fire("held to the ear");
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {
        }
    };

    VoiceHandback(Context context) {
        this.context = context.getApplicationContext();
    }

    void onToPhone(VoiceLink.ToPhone t) {
        toPhone = t == null ? how -> { } : t;
    }

    /** The voice runs on a computer now; {@code ear}: the proximity sensor counts too. */
    void begin(boolean ear) {
        main.post(() -> {
            if (on) return;
            on = true;
            done = false;
            farSince = -1;
            notification();
            receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent i) {
                    fire("its button");
                }
            };
            IntentFilter f = new IntentFilter(ACTION);
            // The flag is Android 13's; older ones take the call and ignore it. A debug build lets adb press the
            // button too (am broadcast -a ru.toxblh.otsvet.VOICE_TO_PHONE -p ru.toxblh.otsvet.dev).
            context.registerReceiver(receiver, f,
                    BuildConfig.DEBUG ? Context.RECEIVER_EXPORTED : Context.RECEIVER_NOT_EXPORTED);
            if (ear) {
                sensors = context.getSystemService(SensorManager.class);
                Sensor s = sensors == null ? null : sensors.getDefaultSensor(Sensor.TYPE_PROXIMITY);
                if (s != null) sensors.registerListener(near, s, SensorManager.SENSOR_DELAY_NORMAL, main);
                else sensors = null;
            }
        });
    }

    void end() {
        main.post(() -> {
            if (!on) return;
            on = false;
            if (sensors != null) sensors.unregisterListener(near);
            sensors = null;
            try {
                if (receiver != null) context.unregisterReceiver(receiver);
            } catch (IllegalArgumentException ignored) {
                // Not registered.
            }
            receiver = null;
            NotificationManager nm = context.getSystemService(NotificationManager.class);
            if (nm != null) nm.cancel(ID);
        });
    }

    private void fire(String how) {
        if (!on || done) return;
        done = true;
        Log.i("voice over Otsvet: the call is taken back to the phone (" + how + ")");
        toPhone.toPhone(how);
    }

    private void notification() {
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm == null) return;
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, context.getString(R.string.voice_channel),
                NotificationManager.IMPORTANCE_LOW));
        Intent i = new Intent(ACTION).setPackage(context.getPackageName());
        PendingIntent take = PendingIntent.getBroadcast(context, ID, i,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(context.getString(R.string.voice_on_computer))
                .setContentText(context.getString(R.string.voice_on_computer_text))
                .setOngoing(true)
                .setCategory(Notification.CATEGORY_CALL)
                .addAction(new Notification.Action.Builder(null, context.getString(R.string.voice_take), take).build())
                .build();
        try {
            nm.notify(ID, n);
        } catch (SecurityException noPermission) {
            Log.i("voice over Otsvet: no notification (" + noPermission.getClass().getSimpleName() + ")");
        }
    }
}
