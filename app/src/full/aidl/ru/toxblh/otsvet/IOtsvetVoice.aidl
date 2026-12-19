// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

// VoiceEngine in Shizuku's user service (the shell's process), as the app sees it.
interface IOtsvetVoice {
    // Shizuku's own: the service goes when the app unbinds it.
    void destroy() = 16777114;

    boolean interceptable() = 1;

    int start(String host, int port, in byte[] keyDown, in byte[] keyUp) = 2;

    void stop() = 3;

    String state() = 4;
}
