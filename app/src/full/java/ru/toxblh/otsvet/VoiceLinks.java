// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import android.content.Context;

/** The full build: the voice over Otsvet through Shizuku. */
final class VoiceLinks {
    private VoiceLinks() {
    }

    static VoiceLink create(Context context) {
        return new ShizukuVoice(context.getApplicationContext());
    }
}
