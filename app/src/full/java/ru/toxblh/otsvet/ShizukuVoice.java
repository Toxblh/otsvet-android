// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.IBinder;
import android.os.RemoteException;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import rikka.shizuku.Shizuku;

/**
 * The voice over Otsvet through Shizuku: VoiceEngine in Shizuku's user service, a process with the shell's rights
 * ({@code CALL_AUDIO_INTERCEPTION}). Bound while the person has it on and Shizuku runs and allows Otsvet.
 */
final class ShizukuVoice implements VoiceLink {
    private static final String PREF = "voice_over_otsvet";
    private static final String EAR = "voice_ear";
    private static final int ASK = 4701;

    private final Context context;
    private final SharedPreferences prefs;
    private volatile IOtsvetVoice service;
    private volatile Boolean interceptable;
    private volatile Changed changed = () -> { };
    private CountDownLatch bound = new CountDownLatch(1);
    private final VoiceHandback handback;

    private final Shizuku.UserServiceArgs args;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            if (binder == null || !binder.pingBinder()) return;
            IOtsvetVoice s = IOtsvetVoice.Stub.asInterface(binder);
            service = s;
            try {
                interceptable = s.interceptable();
            } catch (RemoteException | RuntimeException e) {
                interceptable = false;
            }
            Log.i("voice over Otsvet: Shizuku's service is up, the modem "
                    + (Boolean.TRUE.equals(interceptable) ? "lets a call's voice out" : "keeps a call's voice"));
            bound.countDown();
            changed.changed();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            if (on()) Problems.report("voice", "Shizuku's voice service went away (" + state() + ")");
            service = null;
            bound = new CountDownLatch(1);
            changed.changed();
        }
    };

    ShizukuVoice(Context context) {
        this.context = context;
        prefs = context.getSharedPreferences("otsvet", Context.MODE_PRIVATE);
        handback = new VoiceHandback(context);
        args = new Shizuku.UserServiceArgs(new ComponentName(context.getPackageName(), VoiceUserService.class.getName()))
                .daemon(false)
                .processNameSuffix("voice")
                .debuggable(BuildConfig.DEBUG)
                .version(BuildConfig.VERSION_CODE);
        Shizuku.addBinderReceivedListenerSticky(this::bindIfAllowed);
        Shizuku.addBinderDeadListener(() -> {
            if (service != null) Problems.report("voice", "Shizuku stopped while its voice service was bound");
            service = null;
            bound = new CountDownLatch(1);
            changed.changed();
        });
        Shizuku.addRequestPermissionResultListener((code, result) -> {
            if (code != ASK) return;
            Log.i("voice over Otsvet: Shizuku " + (result == PackageManager.PERMISSION_GRANTED ? "allows" : "refuses"));
            bindIfAllowed();
            changed.changed();
        });
    }

    private static boolean shizukuRuns() {
        try {
            return Shizuku.pingBinder();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean allowed() {
        try {
            return shizukuRuns() && !Shizuku.isPreV11()
                    && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void bindIfAllowed() {
        if (!on() || !allowed() || service != null) return;
        try {
            Shizuku.bindUserService(args, connection);
        } catch (RuntimeException e) {
            Log.w("voice over Otsvet: Shizuku's service did not start", e);
        }
    }

    @Override
    public boolean on() {
        return prefs.getBoolean(PREF, false);
    }

    @Override
    public void setOn(Activity from, boolean on) {
        prefs.edit().putBoolean(PREF, on).apply();
        if (on) {
            if (shizukuRuns() && !allowed()) {
                try {
                    Shizuku.requestPermission(ASK);
                } catch (RuntimeException e) {
                    Log.w("voice over Otsvet: Shizuku's permission could not be asked", e);
                }
            }
            bindIfAllowed();
        } else {
            stop();
            try {
                Shizuku.unbindUserService(args, connection, true);
            } catch (RuntimeException ignored) {
                // Shizuku is not running: nothing is bound.
            }
            service = null;
        }
        changed.changed();
    }

    @Override
    public boolean ready() {
        return why() == null;
    }

    @Override
    public String why() {
        if (!on()) return "switched off";
        if (!shizukuRuns()) return "Shizuku is not running";
        if (!allowed()) return "Shizuku has not allowed Otsvet";
        if (service == null) return "Shizuku's service is starting";
        if (!Boolean.TRUE.equals(interceptable)) return "this phone's modem does not let a call's voice out";
        return null;
    }

    @Override
    public int start(String host, int port, byte[] keyDown, byte[] keyUp) throws Exception {
        bindIfAllowed();
        IOtsvetVoice s = service;
        if (s == null && bound.await(3, TimeUnit.SECONDS)) s = service;
        if (s == null) throw new IllegalStateException(why() == null ? "Shizuku's service is not up" : why());
        int port2 = s.start(host, port, keyDown, keyUp);
        handback.begin(earOn());
        return port2;
    }

    @Override
    public void stop() {
        handback.end();
        IOtsvetVoice s = service;
        if (s == null) return;
        try {
            s.stop();
        } catch (RemoteException | RuntimeException e) {
            Log.w("voice over Otsvet: stopping: " + e.getClass().getSimpleName());
        }
    }

    @Override
    public String state() {
        IOtsvetVoice s = service;
        if (s == null) return why() == null ? "idle" : why();
        try {
            return s.state();
        } catch (RemoteException | RuntimeException e) {
            return "the service is gone";
        }
    }

    @Override
    public void onToPhone(ToPhone t) {
        handback.onToPhone(t);
    }

    @Override
    public boolean earOn() {
        return prefs.getBoolean(EAR, true);
    }

    @Override
    public void setEarOn(boolean on) {
        prefs.edit().putBoolean(EAR, on).apply();
    }

    @Override
    public void onChanged(Changed c) {
        changed = c == null ? () -> { } : c;
    }
}
