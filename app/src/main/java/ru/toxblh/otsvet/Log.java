// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

/**
 * Otsvet's log: logcat, under one tag. Named like {@code android.util.Log} on purpose, as in Luch: the app's classes
 * use this one by not importing Android's. Nothing that names a person goes in: the calls code logs through
 * {@link CallRedact} (PROTOCOL.md 8).
 */
final class Log {
    static final String TAG = "Otsvet";
    /** The last lines, for an error report (Reports scrubs them before anything leaves). */
    private static final int KEEP = 200;
    private static final java.util.ArrayDeque<String> LAST = new java.util.ArrayDeque<>();

    private Log() {
    }

    private static void keep(char level, String msg) {
        String line = new java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.ROOT).format(new java.util.Date())
                + " " + level + " " + (msg.length() > 500 ? msg.substring(0, 500) : msg);
        synchronized (LAST) {
            if (LAST.size() >= KEEP) LAST.removeFirst();
            LAST.addLast(line);
        }
    }

    /** The last log lines, oldest first. */
    static java.util.List<String> last() {
        synchronized (LAST) {
            return new java.util.ArrayList<>(LAST);
        }
    }

    static void i(String msg) {
        keep('I', msg);
        android.util.Log.i(TAG, msg);
    }

    static void w(String msg) {
        keep('W', msg);
        android.util.Log.w(TAG, msg);
    }

    static void w(String msg, Throwable tr) {
        keep('W', msg + ": " + tr);
        android.util.Log.w(TAG, msg, tr);
    }
}
