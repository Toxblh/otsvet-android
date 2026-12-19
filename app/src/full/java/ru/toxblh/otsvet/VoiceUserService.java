// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import android.content.Context;
import android.os.RemoteException;

/** Shizuku's user service: VoiceEngine in a process with the shell's rights, for the app's binder calls. */
public final class VoiceUserService extends IOtsvetVoice.Stub {
    private final VoiceEngine engine;

    /** Shizuku makes the service with a context (its API 13). */
    public VoiceUserService(Context context) {
        engine = new VoiceEngine(context);
    }

    public VoiceUserService() {
        engine = new VoiceEngine(null);
    }

    @Override
    public void destroy() {
        engine.stop();
        System.exit(0);
    }

    @Override
    public boolean interceptable() {
        return engine.interceptable();
    }

    @Override
    public int start(String host, int port, byte[] keyDown, byte[] keyUp) throws RemoteException {
        try {
            return engine.start(host, port, keyDown, keyUp);
        } catch (Exception e) {
            // The words go to the app; a RemoteException carries no cause across.
            throw new IllegalStateException(e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : ": " + e.getMessage()));
        }
    }

    @Override
    public void stop() {
        engine.stop();
    }

    @Override
    public String state() {
        return engine.state();
    }
}
