// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import android.app.Activity;

/**
 * The call's voice over Otsvet (PROTOCOL.md 5, experimental): what carries it on this phone. The full build has one
 * (Shizuku runs VoiceEngine with the shell's rights); the store build has none ({@link VoiceLinks#create} gives null).
 */
interface VoiceLink {
    /** Whether a call's voice can go over Otsvet now: switched on, Shizuku running and allowed, the modem willing. */
    boolean ready();

    /** Why not, in words, when {@link #ready} is false. */
    String why();

    /** Starts both streams with the computer at {@code host}; gives this end's UDP port. */
    int start(String host, int port, byte[] keyDown, byte[] keyUp) throws Exception;

    void stop();

    /** How the streams go, for the log and the screen: counts only. */
    String state();

    /** The person's switch: off by default. Asks Shizuku for its permission when switched on. */
    void setOn(Activity from, boolean on);

    boolean on();

    /** Called when what {@link #ready} says may have changed. */
    interface Changed {
        void changed();
    }

    void onChanged(Changed c);

    /** The person takes the call back on the phone while its voice is on a computer: {@code how} for the log. */
    interface ToPhone {
        void toPhone(String how);
    }

    void onToPhone(ToPhone t);

    /** "Held to the ear, the call comes back to the phone": on by default. */
    boolean earOn();

    void setEarOn(boolean on);
}
