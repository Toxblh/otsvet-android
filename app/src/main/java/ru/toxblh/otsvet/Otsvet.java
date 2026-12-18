// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * What the whole app shares (PROTOCOL.md 1): this phone's id, name and model, the service types and ports, whether it
 * is available to computers, and the computers seen on the network ({@code _otsvet-pc._tcp}) for the back channel.
 */
final class Otsvet {
    /** The protocol's version: {@code v} in the TXT, the hello and the welcome. */
    static final int VERSION = 1;
    static final String TYPE_PHONE = "_otsvet._tcp", TYPE_COMPUTER = "_otsvet-pc._tcp";
    /** The phone's TLS control port (any free one when it is taken); the computer's back channel's by default. */
    static final int PORT = 47820, COMPUTER_PORT = 47822;
    static final String APP = "otsvet-android/" + BuildConfig.VERSION_NAME;
    private static final String PREFS = "otsvet";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final List<Runnable> LISTENERS = new CopyOnWriteArrayList<>();

    private Otsvet() {
    }

    static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** A random UUID made once and kept: names change, the id does not. */
    static synchronized String id(Context c) {
        SharedPreferences p = prefs(c);
        String id = p.getString("id", "");
        if (id.isEmpty()) {
            id = UUID.randomUUID().toString();
            p.edit().putString("id", id).apply();
        }
        return id;
    }

    /** The phone's name for people: the one in its settings, else the model. */
    static String name(Context c) {
        String name = Settings.Global.getString(c.getContentResolver(), Settings.Global.DEVICE_NAME);
        if (name == null || name.trim().isEmpty()) name = Build.MODEL;
        name = name.trim();
        // The debug build beside a release: the two must not look alike to a computer.
        if (c.getPackageName().endsWith(".dev")) name = name + " (dev)";
        return name.length() > 200 ? name.substring(0, 200) : name;
    }

    static String model() {
        String m = Build.MODEL == null || Build.MODEL.trim().isEmpty() ? "Android" : Build.MODEL.trim();
        return m;
    }

    /** "Available to computers": the foreground service runs (on by default only once the person turned it on). */
    static boolean enabled(Context c) {
        return prefs(c).getBoolean("enabled", false);
    }

    static void setEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean("enabled", on).apply();
        if (on) OtsvetService.start(c);
        else c.stopService(new android.content.Intent(c, OtsvetService.class));
        changed();
    }

    // ---- the computers seen on the network, by their id (PROTOCOL.md 1, 4) ----

    /** A computer announced as {@code _otsvet-pc._tcp}: where its back channel is. */
    static final class Computer {
        final String id, name, host;
        final int port;

        Computer(String id, String name, String host, int port) {
            this.id = id;
            this.name = name;
            this.host = host;
            this.port = port;
        }
    }

    private static final Map<String, Computer> NEARBY = new ConcurrentHashMap<>();

    static void nearby(String id, Computer c) {
        if (c == null) NEARBY.remove(id);
        else NEARBY.put(id, c);
    }

    static Computer nearby(String id) {
        return id == null ? null : NEARBY.get(id);
    }

    static void clearNearby() {
        NEARBY.clear();
    }

    // ---- the computers connected now, by their certificate ----

    private static final Map<String, Integer> CONNECTED = new ConcurrentHashMap<>();

    static void connected(String fp, boolean on) {
        CONNECTED.merge(fp, on ? 1 : -1, (a, b) -> a + b <= 0 ? null : a + b);
        changed();
    }

    static boolean connected(String fp) {
        return fp != null && CONNECTED.containsKey(fp);
    }

    // ---- the main screen listens ----

    static void listen(Runnable r) {
        LISTENERS.add(r);
    }

    static void unlisten(Runnable r) {
        LISTENERS.remove(r);
    }

    /** Something the main screen shows changed: it redraws, on the main thread. */
    static void changed() {
        MAIN.post(() -> {
            for (Runnable r : LISTENERS) r.run();
        });
    }
}
