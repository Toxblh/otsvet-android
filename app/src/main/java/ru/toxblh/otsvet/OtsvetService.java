// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Map;

/**
 * "Available to computers": a foreground service, so that calls reach the computers with the app closed. It keeps
 * the TLS control port open ({@link ControlServer}), announces this phone as {@code _otsvet._tcp} with the TXT of
 * PROTOCOL.md 1 ({@code v}, {@code id}, {@code name}, {@code model}), and lists the computers announced as
 * {@code _otsvet-pc._tcp} for the back channel.
 */
public class OtsvetService extends Service {
    private static final String CHANNEL = "otsvet-service";
    static volatile boolean running;
    /** The service name mDNS took for this phone, null until announced. */
    static volatile String announced;

    private final Handler main = new Handler(Looper.getMainLooper());
    private ControlServer server;
    private NsdManager nsd;
    private NsdManager.RegistrationListener registration;
    private NsdManager.DiscoveryListener discovery;
    private WifiManager.MulticastLock multicast;
    private final ArrayDeque<NsdServiceInfo> toResolve = new ArrayDeque<>();
    private boolean resolving, destroyed, refused;
    private int nameTry;

    static void start(Context context) {
        try {
            context.startForegroundService(new Intent(context, OtsvetService.class));
        } catch (IllegalStateException | SecurityException notNow) {
            // Android 12+: not from the background; the app's screen or the next boot starts it.
            Log.i("service not started now: " + notNow.getClass().getSimpleName());
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Reports.install(this);
        goForeground();
        if (refused) return;
        running = true;
        nsd = getSystemService(NsdManager.class);
        WifiManager wifi = getApplicationContext().getSystemService(WifiManager.class);
        if (wifi != null) {
            multicast = wifi.createMulticastLock("otsvet-mdns");
            multicast.setReferenceCounted(false);
            multicast.acquire();
        }
        server = new ControlServer(this);
        int port = server.start();
        if (port > 0) {
            announce(port);
            browse();
        }
        Calls.refresh(this);
        Otsvet.changed();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!refused) goForeground();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        running = false;
        announced = null;
        main.removeCallbacksAndMessages(null);
        try {
            if (registration != null) nsd.unregisterService(registration);
        } catch (RuntimeException ignored) {
        }
        try {
            if (discovery != null) nsd.stopServiceDiscovery(discovery);
        } catch (RuntimeException ignored) {
        }
        Otsvet.clearNearby();
        if (multicast != null && multicast.isHeld()) multicast.release();
        if (server != null) server.stop();
        Calls.stop();
        Otsvet.changed();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void goForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, getString(R.string.service_channel),
                NotificationManager.IMPORTANCE_MIN));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.service_text))
                .setContentIntent(open)
                .setOngoing(true)
                .build();
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(1, n);
        } catch (IllegalStateException notNow) {
            // Android 12+ refuses a foreground service started from the background (a sticky restart).
            Log.i("service not in the foreground now: " + notNow.getClass().getSimpleName());
            refused = true;
            stopSelf();
        }
    }

    private void announce(int port) {
        if (destroyed) return;
        NsdServiceInfo info = new NsdServiceInfo();
        // A name unique among the device's services; computers show the TXT "name", not this.
        String base = Otsvet.name(this) + " · Otsvet";
        info.setServiceName(nameTry == 0 ? base : base + " (" + (nameTry + 1) + ")");
        info.setServiceType(Otsvet.TYPE_PHONE);
        info.setPort(port);
        info.setAttribute("v", String.valueOf(Otsvet.VERSION));
        info.setAttribute("id", Otsvet.id(this));
        info.setAttribute("name", Otsvet.name(this));
        info.setAttribute("model", Otsvet.model());
        registration = new NsdManager.RegistrationListener() {
            @Override
            public void onServiceRegistered(NsdServiceInfo s) {
                Log.i("announced on port " + port);
                announced = s.getServiceName();
                Otsvet.changed();
            }

            @Override
            public void onRegistrationFailed(NsdServiceInfo s, int error) {
                Log.w("announce failed: " + error);
                if (nameTry < 3) {
                    nameTry++;
                    main.postDelayed(() -> announce(port), 1000);
                }
            }

            @Override
            public void onServiceUnregistered(NsdServiceInfo s) {
            }

            @Override
            public void onUnregistrationFailed(NsdServiceInfo s, int error) {
            }
        };
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, registration);
    }

    /** The computers' back channels ({@code _otsvet-pc._tcp}), by their TXT id. */
    private void browse() {
        discovery = new NsdManager.DiscoveryListener() {
            @Override
            public void onStartDiscoveryFailed(String type, int error) {
                Log.w("looking for computers failed: " + error);
            }

            @Override
            public void onStopDiscoveryFailed(String type, int error) {
            }

            @Override
            public void onDiscoveryStarted(String type) {
            }

            @Override
            public void onDiscoveryStopped(String type) {
            }

            @Override
            public void onServiceFound(NsdServiceInfo s) {
                main.post(() -> {
                    if (destroyed) return;
                    toResolve.add(s);
                    resolveNext();
                });
            }

            @Override
            public void onServiceLost(NsdServiceInfo s) {
                // Kept: the last address is still the best guess for the back channel.
            }
        };
        nsd.discoverServices(Otsvet.TYPE_COMPUTER, NsdManager.PROTOCOL_DNS_SD, discovery);
    }

    @SuppressWarnings("deprecation")   // resolveService: its replacement needs API 34, this runs from 26
    private void resolveNext() {
        if (destroyed || resolving || toResolve.isEmpty()) return;
        resolving = true;
        NsdServiceInfo next = toResolve.poll();
        nsd.resolveService(next, new NsdManager.ResolveListener() {
            @Override
            public void onResolveFailed(NsdServiceInfo s, int error) {
                main.post(() -> {
                    resolving = false;
                    resolveNext();
                });
            }

            @Override
            public void onServiceResolved(NsdServiceInfo s) {
                Map<String, byte[]> txt = s.getAttributes();
                String id = text(txt, "id");
                String name = text(txt, "name");
                if (id != null && s.getHost() != null && "1".equals(text(txt, "v"))) {
                    Otsvet.nearby(id, new Otsvet.Computer(id, name, s.getHost().getHostAddress(), s.getPort()));
                    Log.i("a computer nearby, back channel port " + s.getPort());
                }
                main.post(() -> {
                    resolving = false;
                    resolveNext();
                });
            }
        });
    }

    private static String text(Map<String, byte[]> txt, String key) {
        byte[] b = txt == null ? null : txt.get(key);
        return b == null ? null : new String(b, StandardCharsets.UTF_8);
    }
}
