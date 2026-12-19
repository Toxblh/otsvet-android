// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

/**
 * Failures the app lives through but a person notices (the voice did not start, a computer's pairing failed): to
 * {@link Reports}, which the app sets as the sink. Plain Java: the calls code (CallsHub) calls it in the JVM tests
 * too, where there is no sink.
 */
final class Problems {
    interface Sink {
        void problem(String component, String message, Throwable e);
    }

    static volatile Sink sink;

    private Problems() {
    }

    static void report(String component, String message) {
        report(component, message, null);
    }

    static void report(String component, String message, Throwable e) {
        Sink s = sink;
        if (s == null) return;
        try {
            s.problem(component, message, e);
        } catch (Throwable ignored) {
            // a report never fails the app
        }
    }
}
