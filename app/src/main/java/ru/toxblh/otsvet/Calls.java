// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Phone calls on a computer (PROTOCOL.md 5): the one {@link CallsHub} of this phone over Android's telephony
 * ({@link CallsWatch}, {@link TelecomActions}), the pairings ({@link Gate}) and the settings kept in the app's
 * preferences. Only on a device that makes phone calls ({@link #supported}); elsewhere there is no hub and nothing
 * about calls in any welcome.
 */
final class Calls {
    static final String PHONE_STATE = "android.permission.READ_PHONE_STATE",
            CALL_LOG = "android.permission.READ_CALL_LOG", CONTACTS = "android.permission.READ_CONTACTS";
    static final long ASK_MS = 60_000;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile CallsHub hub;
    private static CallsWatch watch;

    private Calls() {
    }

    /** A phone with a modem; not a tablet without one. */
    static boolean supported(Context c) {
        return c.getPackageManager().hasSystemFeature(PackageManager.FEATURE_TELEPHONY);
    }

    static boolean granted(Context c, String permission) {
        return c.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    /** The hub if it was made, without making it (an error report's state). */
    static CallsHub existing() {
        return hub;
    }

    /** The hub, or null on a device without phone calls. */
    static CallsHub hub(Context context) {
        CallsHub h = hub;
        if (h != null) return h;
        synchronized (Calls.class) {
            if (hub != null) return hub;
            Context c = context.getApplicationContext();
            if (!supported(c)) return null;
            SharedPreferences prefs = c.getSharedPreferences("otsvet_calls", Context.MODE_PRIVATE);
            CallsConsent consent = new CallsConsent(new Gate.Store() {
                @Override
                public String load() {
                    return prefs.getString("consent", "");
                }

                @Override
                public void save(String json) {
                    prefs.edit().putString("consent", json).apply();
                }
            });
            watch = new CallsWatch(c);
            CallsHub made = new CallsHub(consent, () -> fingerprints(c), new TelecomActions(c), watch, Log::i);
            watch.hub = made;
            made.wire((fp, name, want, answer) -> ask(c, made, fp, name, want, answer),
                    (fp, mode) -> BackChannel.tell(c, fp, mode),
                    new CallsBt(new BtRadio(c), SystemClock::elapsedRealtime), SystemClock::elapsedRealtime);
            PhoneBook book = new PhoneBook(c);
            made.book(book);
            book.watch(() -> {
                made.bookChanged();
                MAIN.postDelayed(made::bookDue, CallsHub.BOOK_EVERY_MS + 1000);
            });
            VoiceLink voice = VoiceLinks.create(c);
            if (voice != null) {
                made.voiceLink(voice);
                voice.onToPhone(made::voiceToPhone);
                voice.onChanged(() -> {
                    made.voiceChanged();
                    Otsvet.changed();
                });
            }
            hub = made;
            return made;
        }
    }

    /**
     * A computer asks for more of the calls than it has: the phone's one prompt (Gate), with Allow and Deny, for a
     * minute. Allowed without the permissions the setting needs, the main screen opens to ask for them.
     */
    private static void ask(Context c, CallsHub h, String fp, String name, String want, CallsHub.Answer answer) {
        String who = name == null || name.trim().isEmpty() ? c.getString(R.string.calls_a_computer) : name.trim();
        if (!ControlServer.gate(c).takeCard()) {
            answer.deny("busy");
            return;
        }
        String question = c.getString(CallsConsent.VOICE.equals(want) ? R.string.calls_ask_voice
                : R.string.calls_ask_notify, who);
        PairPrompt[] card = {null};
        Runnable[] timeout = {null};
        PairPrompt.Answer a = new PairPrompt.Answer() {
            private void end(Runnable then) {
                MAIN.removeCallbacks(timeout[0]);
                ControlServer.gate(c).promptEnded();
                PairPrompt p = card[0];
                if (p != null) p.dismiss();
                then.run();
            }

            @Override
            public void allow() {
                end(() -> {
                    if (!granted(c, PHONE_STATE) || (CallsConsent.VOICE.equals(want) && !BtRadio.permitted(c))) {
                        MainActivity.open(c);
                    }
                    answer.allow();
                });
            }

            @Override
            public void deny() {
                end(() -> answer.deny("denied"));
            }

            @Override
            public void close() {
                end(() -> answer.deny("dismissed"));
            }
        };
        timeout[0] = () -> {
            ControlServer.gate(c).promptEnded();
            PairPrompt p = card[0];
            if (p != null) p.dismiss();
            answer.deny("timeout");
        };
        card[0] = PairPrompt.ask(c, who, question, a);
        MAIN.postDelayed(timeout[0], ASK_MS);
    }

    /** While a Bluetooth pairing waits for something, the hub is told the time once a second. */
    static void ticking(CallsHub h) {
        MAIN.removeCallbacksAndMessages(TICK);
        MAIN.postAtTime(new Runnable() {
            @Override
            public void run() {
                h.tick();
                if (h.btBusy()) MAIN.postAtTime(this, TICK, SystemClock.uptimeMillis() + 1000);
            }
        }, TICK, SystemClock.uptimeMillis() + 1000);
    }

    private static final Object TICK = new Object();

    private static Collection<String> fingerprints(Context c) {
        List<String> out = new ArrayList<>();
        for (Gate.Computer s : ControlServer.gate(c).paired()) out.add(s.fp);
        return out;
    }

    /**
     * The service started, a setting was changed or a permission was answered: the telephony is watched when calls
     * are on for a computer, with whatever may be read now, and let be when for none.
     */
    static void refresh(Context context) {
        CallsHub h = hub(context);
        if (h == null) return;
        h.btName(btName(context));
        h.refresh();
        watch.again();
    }

    /** The service stopped: nobody can hear of calls. */
    static void stop() {
        if (watch != null) watch.watching(false);
        hub = null;
        watch = null;
    }

    /** This phone's Bluetooth name, when the app may read it (Nearby devices on Android 12+), else null. */
    @android.annotation.SuppressLint("MissingPermission")   // checked just below, and a refusal is caught
    private static String btName(Context c) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 31 && !granted(c, BtRadio.CONNECT)) return null;
            android.bluetooth.BluetoothManager m = c.getSystemService(android.bluetooth.BluetoothManager.class);
            android.bluetooth.BluetoothAdapter a = m == null ? null : m.getAdapter();
            String name = a == null ? null : a.getName();
            return name == null || name.trim().isEmpty() ? null : name.trim();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
