// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import android.annotation.SuppressLint;
import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;

import java.lang.reflect.Method;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;

/**
 * The call's voice over Otsvet (PROTOCOL.md 5 and 6), in a process with the shell's rights (Shizuku's user service,
 * or {@code app_process} from adb): the far end's voice taken from the call's downlink and sent to the computer,
 * the computer's microphone put into the call's uplink. Android lets this only with {@code CALL_AUDIO_INTERCEPTION}
 * (the shell has it) and a modem that allows it ({@code isPstnCallAudioInterceptable}).
 *
 * <p>Plain samples both ways: S16LE mono at 16 kHz in 20 ms frames (640 bytes), one frame a datagram.
 */
final class VoiceEngine {
    static final int RATE = 16000;
    static final int FRAME_MS = 20;
    static final int FRAME_BYTES = RATE * FRAME_MS / 1000 * 2;
    /** The play-out's own buffer: about 40 ms, as the protocol says. */
    private static final int PLAY_BUFFER = FRAME_BYTES * 2;

    final Context context;
    final AudioManager audio;
    private volatile Session session;
    private volatile String last = "idle";

    VoiceEngine(Context given) {
        context = shellContext(given);
        audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
    }

    /**
     * The shell's own identity: AppOps and the audio server check the package against the process's uid. The
     * attribution source is asked for by Android 12 and later only.
     */
    @SuppressLint({"PrivateApi", "DiscouragedPrivateApi", "NewApi"})
    static Context shellContext(Context given) {
        Context base = given;
        if (base == null) {
            try {
                if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
                Class<?> at = Class.forName("android.app.ActivityThread");
                Object thread = at.getMethod("systemMain").invoke(null);
                base = (Context) at.getMethod("getSystemContext").invoke(thread);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("no system context", e);
            }
        }
        return new ContextWrapper(base) {
            @Override
            public String getPackageName() {
                return "com.android.shell";
            }

            @Override
            public String getOpPackageName() {
                return "com.android.shell";
            }

            @Override
            public AttributionSource getAttributionSource() {
                return new AttributionSource.Builder(Process.myUid()).setPackageName("com.android.shell").build();
            }

            @Override
            public Context getApplicationContext() {
                return this;
            }
        };
    }

    /** Whether the modem lets a call's voice be taken and given: false when it cannot be asked. */
    boolean interceptable() {
        try {
            return (Boolean) AudioManager.class.getMethod("isPstnCallAudioInterceptable").invoke(audio);
        } catch (ReflectiveOperationException | RuntimeException e) {
            last = "interceptable: " + cause(e);
            return false;
        }
    }

    String state() {
        Session s = session;
        return s != null ? "running: " + s.counts() : last;
    }

    /**
     * Starts both streams to the computer at {@code host}: down (the far end's voice) to its {@code port} sealed with
     * {@code keyDown}, up (its microphone) taken only from {@code host} and opened with {@code keyUp}. Gives this
     * end's UDP port.
     */
    synchronized int start(String host, int port, byte[] keyDown, byte[] keyUp) throws Exception {
        stop();
        Session s = new Session(InetAddress.getByName(host), port, keyDown, keyUp);
        try {
            s.open();
        } catch (Exception e) {
            s.close();
            last = "failed: " + cause(e);
            throw e;
        }
        session = s;
        last = "running";
        return s.socket.getLocalPort();
    }

    synchronized void stop() {
        Session s = session;
        session = null;
        if (s != null) {
            s.close();
            last = "stopped: " + s.counts();
        }
    }

    private static String cause(Throwable e) {
        while (e instanceof java.lang.reflect.InvocationTargetException && e.getCause() != null) {
            e = e.getCause();
        }
        String m = e.getMessage();
        return e.getClass().getSimpleName() + (m == null ? "" : ": " + m.trim());
    }

    private final class Session {
        final InetAddress peer;
        final int peerPort;
        final VoiceWire.Giver giver;
        final VoiceWire.Taker taker;
        DatagramSocket socket;
        AudioRecord record;
        AudioTrack track;
        Thread up;
        Thread down;
        volatile boolean running = true;
        volatile long sent;
        volatile long heard;
        volatile String failure;
        /** The handset kept quiet (CALL_REDIRECT) by this session: given back (NORMAL) when it ends. */
        volatile boolean quieted;
        volatile int requieted;
        Thread keep;

        Session(InetAddress peer, int peerPort, byte[] keyDown, byte[] keyUp) throws Exception {
            this.peer = peer;
            this.peerPort = peerPort;
            giver = new VoiceWire.Giver(keyDown);
            taker = new VoiceWire.Taker(keyUp);
        }

        String counts() {
            return "sent " + sent + ", heard " + heard + ", handset " + (quieted ? "quiet" : "not quieted")
                    + (requieted > 0 ? " (again " + requieted + "x)" : "") + (failure == null ? "" : ", " + failure);
        }

        void open() throws Exception {
            socket = new DatagramSocket(new InetSocketAddress(0));
            AudioFormat in = new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build();
            AudioFormat out = new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build();
            record = downlink(in);
            track = uplink(out);
            record.startRecording();
            track.play();
            down = new Thread(this::sendDown, "otsvet-voice-down");
            up = new Thread(this::playUp, "otsvet-voice-up");
            down.start();
            up.start();
            if (audio.getMode() == AudioManager.MODE_IN_CALL) {
                quiet();
                keep = new Thread(this::keepQuiet, "otsvet-voice-quiet");
                keep.start();
            }
        }

        /**
         * The phone's own handset and microphone out of the call while its voice goes to the computer: the audio mode
         * CALL_REDIRECT (5). The interception alone leaves the microphone in the call and, on Bluetooth hands-free, the
         * far end's voice there too. The mode is this process's while it holds it: the audio service gives it back
         * when the process ends, and {@link #close} gives it back with NORMAL (never IN_CALL: that would keep the
         * phone in a call's mode after the call).
         */
        @SuppressLint("WrongConstant")
        private void quiet() {
            try {
                audio.setMode(5 /* MODE_CALL_REDIRECT */);
                quieted = audio.getMode() == 5;
            } catch (RuntimeException e) {
                quieted = false;
                failure = "quiet: " + cause(e);
            }
        }

        /** Telecom sets IN_CALL again on its own (a route change, a hold): the handset is quieted again. */
        private void keepQuiet() {
            while (running) {
                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    return;
                }
                if (!running) return;
                int m = audio.getMode();
                if (m == AudioManager.MODE_NORMAL) return;
                if (m == AudioManager.MODE_IN_CALL && quieted) {
                    quiet();
                    requieted++;
                }
            }
        }

        /** The far end's voice, frame by frame, to the computer. */
        private void sendDown() {
            byte[] frame = new byte[FRAME_BYTES];
            long t0 = SystemClock.elapsedRealtimeNanos();
            try {
                while (running) {
                    int got = 0;
                    while (got < FRAME_BYTES && running) {
                        int n = record.read(frame, got, FRAME_BYTES - got);
                        if (n < 0) throw new IllegalStateException("AudioRecord read " + n);
                        got += n;
                    }
                    if (!running) break;
                    long pts = (SystemClock.elapsedRealtimeNanos() - t0) / 1000;
                    byte[] pkt = giver.packet(pts, frame, FRAME_BYTES);
                    socket.send(new DatagramPacket(pkt, pkt.length, peer, peerPort));
                    sent++;
                }
            } catch (Exception e) {
                if (running) failure = "down: " + cause(e);
            }
        }

        /** The computer's microphone into the call. */
        private void playUp() {
            byte[] buf = new byte[1500];
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            try {
                while (running) {
                    socket.receive(p);
                    if (!peer.equals(p.getAddress())) continue;
                    List<byte[]> frames = taker.take(buf, p.getLength());
                    for (byte[] f : frames) {
                        track.write(f, 0, f.length, AudioTrack.WRITE_NON_BLOCKING);
                        heard++;
                    }
                }
            } catch (Exception e) {
                if (running) failure = "up: " + cause(e);
            }
        }

        void close() {
            running = false;
            if (keep != null) {
                keep.interrupt();
                try {
                    keep.join(700);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            if (quieted) {
                try {
                    audio.setMode(AudioManager.MODE_NORMAL);
                } catch (RuntimeException ignored) {
                    // The process's end gives the mode back as well.
                }
            }
            if (socket != null) socket.close();
            if (record != null) {
                try {
                    record.stop();
                } catch (RuntimeException ignored) {
                }
                record.release();
            }
            if (track != null) {
                try {
                    track.stop();
                } catch (RuntimeException ignored) {
                }
                track.release();
            }
            try {
                if (down != null) down.join(500);
                if (up != null) up.join(500);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * The call's downlink as AudioManager builds it ({@code getCallDownlinkExtractionAudioRecord}), with this
     * process's context so that the record is the shell's: AudioManager's own call would take the default identity.
     */
    @SuppressLint({"PrivateApi", "DiscouragedPrivateApi", "SoonBlockedPrivateApi", "MissingPermission"})
    AudioRecord downlink(AudioFormat format) throws Exception {
        int mode = redirectMode();
        AudioAttributes.Builder ab = new AudioAttributes.Builder();
        AudioAttributes.Builder.class.getMethod("setInternalCapturePreset", int.class).invoke(ab, 3 /* MediaRecorder.AudioSource.VOICE_DOWNLINK */);
        AudioRecord.Builder rb = new AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(FRAME_BYTES * 8);
        AudioRecord.Builder.class.getMethod("setAudioAttributes", AudioAttributes.class).invoke(rb, ab.build());
        AudioRecord.Builder.class.getMethod("setCallRedirectionMode", int.class).invoke(rb, mode);
        if (Build.VERSION.SDK_INT >= 31) rb.setContext(context);
        AudioRecord r = rb.build();
        if (r.getState() != AudioRecord.STATE_INITIALIZED) {
            r.release();
            throw new UnsupportedOperationException("the call's downlink did not open");
        }
        return r;
    }

    /** The call's uplink ({@code getCallUplinkInjectionAudioTrack}), the shell's as above. */
    @SuppressLint({"PrivateApi", "DiscouragedPrivateApi", "SoonBlockedPrivateApi", "WrongConstant"})
    AudioTrack uplink(AudioFormat format) throws Exception {
        int mode = redirectMode();
        AudioAttributes.Builder ab = new AudioAttributes.Builder()
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH);
        AudioAttributes.Builder.class.getMethod("setSystemUsage", int.class)
                .invoke(ab, 17 /* USAGE_CALL_ASSISTANT */);
        AudioTrack.Builder tb = new AudioTrack.Builder()
                .setAudioAttributes(ab.build())
                .setAudioFormat(format)
                .setBufferSizeInBytes(PLAY_BUFFER * 2);
        AudioTrack.Builder.class.getMethod("setCallRedirectionMode", int.class).invoke(tb, mode);
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                AudioTrack.Builder.class.getMethod("setContext", Context.class).invoke(tb, context);
            } catch (NoSuchMethodException ignored) {
                // Older builders take the process's identity.
            }
        }
        AudioTrack t = tb.build();
        if (t.getState() != AudioTrack.STATE_INITIALIZED) {
            t.release();
            throw new UnsupportedOperationException("the call's uplink did not open");
        }
        return t;
    }

    /** CALL_REDIRECT_PSTN in a phone call (after checking the modem allows it), VOIP in a VoIP one. */
    private int redirectMode() {
        int m = audio.getMode();
        if (m == AudioManager.MODE_IN_CALL || m == AudioManager.MODE_CALL_SCREENING || m == 5 /* CALL_REDIRECT */) {
            if (!interceptable()) throw new UnsupportedOperationException("the modem does not let a call's voice out");
            return 1;
        }
        if (m == AudioManager.MODE_IN_COMMUNICATION || m == 6 /* COMMUNICATION_REDIRECT */) return 2;
        throw new IllegalStateException("no call in the audio mode now (" + m + ")");
    }

    // ---- from adb, for checking a phone: CLASSPATH=$(pm path ...) app_process / ru.toxblh.otsvet.VoiceEngine ----

    public static void main(String[] args) throws Exception {
        VoiceEngine e = new VoiceEngine(null);
        String what = args.length > 0 ? args[0] : "check";
        System.out.println("uid " + Process.myUid() + ", mode " + e.audio.getMode()
                + ", interceptable " + e.interceptable() + " (" + e.last + ")");
        if (what.equals("start") && args.length >= 5) {
            java.util.Base64.Decoder b = java.util.Base64.getDecoder();
            int p = e.start(args[1], Integer.parseInt(args[2]), b.decode(args[3]), b.decode(args[4]));
            System.out.println("port " + p);
            for (int i = 0; i < 600; i++) {
                Thread.sleep(1000);
                System.out.println(e.state());
            }
            e.stop();
        } else if (what.equals("open")) {
            // The two streams opened and closed, nothing sent: does this phone let them be made now?
            int p = e.start("127.0.0.1", 9, new byte[16], new byte[16]);
            Thread.sleep(1500);
            System.out.println("opened, port " + p + ", " + e.state());
            e.stop();
        }
        System.exit(0);
    }
}
