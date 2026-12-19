// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import android.annotation.SuppressLint;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Process;

import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * Debug builds only, from adb during a call, as the shell:
 * {@code CLASSPATH=$(pm path ru.toxblh.otsvet.dev | cut -d: -f2) app_process / ru.toxblh.otsvet.VoiceLab run i,i+m5,...}
 *
 * <p>Tries the ways of keeping the handset quiet while the voice goes over Otsvet. Each phase (6 s) sets: {@code i}
 * the interception open (a 1 kHz tone, 1 s on and 1 s off, given into the call), {@code m5} the audio mode
 * CALL_REDIRECT, {@code vol} the call's volume at its least, {@code mute} the microphone muted; {@code none} none of
 * them. Meanwhile the phone's microphone, the call's uplink and its downlink are recorded (plain, no redirection),
 * and the intercepted downlink while it is open: /data/local/tmp/lab/NN-stream.raw, S16LE mono 16 kHz.
 */
@SuppressLint({"WrongConstant", "NewApi", "MissingPermission"})
final class VoiceLab {
    private static final int RATE = 16000;
    private static final String DIR = "/data/local/tmp/lab/";

    private final VoiceEngine e;
    private final AudioManager audio;
    private volatile int phase;
    private volatile boolean running = true;
    private final Map<String, double[]> level = new HashMap<>();

    private VoiceLab(VoiceEngine e) {
        this.e = e;
        this.audio = e.audio;
    }

    private static AudioFormat in() {
        return new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build();
    }

    private static AudioFormat out() {
        return new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build();
    }

    @SuppressLint({"PrivateApi", "DiscouragedPrivateApi", "MissingPermission"})
    private AudioRecord preset(int source) throws Exception {
        AudioAttributes.Builder ab = new AudioAttributes.Builder();
        AudioAttributes.Builder.class.getMethod("setInternalCapturePreset", int.class).invoke(ab, source);
        AudioRecord.Builder rb = new AudioRecord.Builder().setAudioFormat(in()).setBufferSizeInBytes(640 * 8);
        AudioRecord.Builder.class.getMethod("setAudioAttributes", AudioAttributes.class).invoke(rb, ab.build());
        if (Build.VERSION.SDK_INT >= 31) rb.setContext(e.context);
        AudioRecord r = rb.build();
        if (r.getState() != AudioRecord.STATE_INITIALIZED) {
            r.release();
            throw new IllegalStateException("preset " + source + " did not open");
        }
        return r;
    }

    private static String state(AudioManager a) {
        return "mode " + a.getMode() + ", call volume " + a.getStreamVolume(AudioManager.STREAM_VOICE_CALL)
                + " (" + a.getStreamMinVolume(AudioManager.STREAM_VOICE_CALL) + ".."
                + a.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL) + "), mic muted " + a.isMicrophoneMute()
                + ", speaker " + a.isSpeakerphoneOn()
                + (Build.VERSION.SDK_INT >= 31 && a.getCommunicationDevice() != null
                ? ", device " + a.getCommunicationDevice().getType() : "");
    }

    /** One recorder into its phase's file, its level kept per second. */
    private void recordInto(String name, AudioRecord r, boolean[] only) {
        Thread t = new Thread(() -> {
            byte[] b = new byte[640];
            int at = -1;
            OutputStream o = null;
            double sum = 0;
            int n = 0;
            try {
                r.startRecording();
                while (running) {
                    if (only != null && !only[0]) {
                        Thread.sleep(20);
                        continue;
                    }
                    int got = r.read(b, 0, b.length);
                    if (got <= 0) {
                        Thread.sleep(5);
                        continue;
                    }
                    if (phase != at) {
                        if (o != null) o.close();
                        at = phase;
                        o = new FileOutputStream(String.format("%s%02d-%s.raw", DIR, at, name));
                    }
                    o.write(b, 0, got);
                    for (int i = 0; i + 1 < got; i += 2) {
                        double s = (short) ((b[i] & 0xff) | (b[i + 1] << 8)) / 32768.0;
                        sum += s * s;
                        n++;
                    }
                    if (n >= RATE) {
                        synchronized (level) {
                            level.put(name, new double[] {10 * Math.log10(sum / n + 1e-12)});
                        }
                        sum = 0;
                        n = 0;
                    }
                }
            } catch (Exception x) {
                System.out.println(name + ": " + x);
            } finally {
                try {
                    if (o != null) o.close();
                } catch (IOException ignored) {
                }
                try {
                    r.stop();
                } catch (RuntimeException ignored) {
                }
            }
        }, "lab-" + name);
        t.start();
    }

    private void run(String[] phases, int seconds) throws Exception {
        new java.io.File(DIR).mkdirs();
        int mode0 = audio.getMode();
        int vol0 = audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL);
        boolean mute0 = false;
        System.out.println("before: " + state(audio));
        if (String.join(",", phases).contains("ear") && Build.VERSION.SDK_INT >= 31) {
            for (android.media.AudioDeviceInfo d : audio.getAvailableCommunicationDevices()) {
                if (d.getType() == android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) {
                    System.out.println("earpiece: " + audio.setCommunicationDevice(d));
                }
            }
        }
        for (String[] s : new String[][] {{"mic", "1"}, {"up", "2"}, {"dn", "3"}}) {
            try {
                AudioRecord r = s[0].equals("mic") ? micRecord() : preset(Integer.parseInt(s[1]));
                recordInto(s[0], r, null);
            } catch (Exception x) {
                System.out.println(s[0] + " not recorded: " + x);
            }
        }
        AudioRecord idn = null;
        AudioTrack tone = null;
        boolean[] open = {false};
        Thread toneThread = null;
        try {
            for (int p = 0; p < phases.length; p++) {
                String ph = phases[p];
                boolean i = ph.contains("i"), m5 = ph.contains("m5"), vol = ph.contains("vol"),
                        mute = ph.contains("mute");
                if (ph.equals("none") || ph.equals("ear")) i = false;
                phase = p;
                if (m5) {
                    try {
                        audio.setMode(5);
                    } catch (RuntimeException x) {
                        System.out.println("setMode(5): " + x);
                    }
                } else if (audio.getMode() == 5) {
                    try {
                        audio.setMode(0);
                    } catch (RuntimeException x) {
                        System.out.println("setMode(" + mode0 + "): " + x);
                    }
                }
                if (i && idn == null) {
                    try {
                        idn = e.downlink(in());
                        tone = e.uplink(out());
                        recordInto("idn", idn, open);
                        open[0] = true;
                        AudioTrack t = tone;
                        tone.play();
                        toneThread = new Thread(() -> playTone(t, open), "lab-tone");
                        toneThread.start();
                    } catch (Exception x) {
                        System.out.println("interception: " + x);
                    }
                } else if (!i && idn != null) {
                    open[0] = false;
                    Thread.sleep(60);
                    idn.release();
                    tone.release();
                    idn = null;
                    tone = null;
                }
                try {
                    audio.setStreamVolume(AudioManager.STREAM_VOICE_CALL,
                            vol ? audio.getStreamMinVolume(AudioManager.STREAM_VOICE_CALL) : vol0, 0);
                } catch (RuntimeException x) {
                    System.out.println("volume: " + x);
                }
                try {
                    audio.setMicrophoneMute(mute || mute0);
                } catch (RuntimeException x) {
                    System.out.println("mute: " + x);
                }
                System.out.println(String.format("phase %02d %s: %s", p, ph, state(audio)));
                for (int sec = 0; sec < seconds; sec++) {
                    Thread.sleep(1000);
                    StringBuilder b = new StringBuilder("   ");
                    synchronized (level) {
                        for (String k : new String[] {"mic", "up", "dn", "idn"}) {
                            double[] v = level.remove(k);
                            b.append(' ').append(k).append(' ')
                                    .append(v == null ? "  -  " : String.format("%5.1f", v[0]));
                        }
                    }
                    System.out.println(b);
                }
            }
        } finally {
            running = false;
            open[0] = false;
            Thread.sleep(100);
            if (idn != null) idn.release();
            if (tone != null) tone.release();
            try {
                if (audio.getMode() != mode0) audio.setMode(mode0);
            } catch (RuntimeException ignored) {
            }
            audio.setStreamVolume(AudioManager.STREAM_VOICE_CALL, vol0, 0);
            audio.setMicrophoneMute(mute0);
            System.out.println("after: " + state(audio));
        }
    }

    @SuppressLint("MissingPermission")
    private AudioRecord micRecord() {
        AudioRecord.Builder rb = new AudioRecord.Builder().setAudioSource(1 /* MIC */).setAudioFormat(in())
                .setBufferSizeInBytes(640 * 8);
        if (Build.VERSION.SDK_INT >= 31) rb.setContext(e.context);
        AudioRecord r = rb.build();
        if (r.getState() != AudioRecord.STATE_INITIALIZED) {
            r.release();
            throw new IllegalStateException("the microphone did not open");
        }
        return r;
    }

    /** 1 kHz at -20 dBFS, a second on and a second off, into the call. */
    private void playTone(AudioTrack t, boolean[] open) {
        short[] f = new short[320];
        long k = 0;
        while (open[0] && running) {
            boolean on = (k / RATE) % 2 == 0;
            for (int j = 0; j < f.length; j++, k++) {
                f[j] = on ? (short) (3277 * Math.sin(2 * Math.PI * 1000 * k / RATE)) : 0;
            }
            try {
                t.write(f, 0, f.length);
            } catch (RuntimeException x) {
                return;
            }
        }
    }

    public static void main(String[] args) throws Exception {
        VoiceEngine e = new VoiceEngine(null);
        System.out.println("uid " + Process.myUid() + ", " + state(e.audio) + ", interceptable " + e.interceptable());
        if (args.length >= 2 && args[0].equals("run")) {
            int seconds = args.length >= 3 ? Integer.parseInt(args[2]) : 6;
            new VoiceLab(e).run(args[1].split(","), seconds);
        } else if (args.length >= 2 && args[0].equals("mic")) {
            e.audio.setMicrophoneMute(args[1].equals("off"));
            System.out.println("now " + state(e.audio));
        } else if (args.length >= 2 && args[0].equals("mode")) {
            e.audio.setMode(Integer.parseInt(args[1]));
            System.out.println("now " + state(e.audio));
        }
        System.exit(0);
    }
}
