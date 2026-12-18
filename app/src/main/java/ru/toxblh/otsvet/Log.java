// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

/**
 * Otsvet's log: logcat, under one tag. Named like {@code android.util.Log} on purpose, as in Luch: the app's classes
 * use this one by not importing Android's. Nothing that names a person goes in: the calls code logs through
 * {@link CallRedact} (PROTOCOL.md 8).
 */
final class Log {
    static final String TAG = "Otsvet";

    private Log() {
    }

    static void i(String msg) {
        android.util.Log.i(TAG, msg);
    }

    static void w(String msg) {
        android.util.Log.w(TAG, msg);
    }

    static void w(String msg, Throwable tr) {
        android.util.Log.w(TAG, msg, tr);
    }
}
