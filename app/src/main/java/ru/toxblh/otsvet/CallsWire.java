// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The messages of PROTOCOL.md 5 as this phone writes and reads them: {@code welcome.calls} and {@code calls} out
 * (what protocol/schema says, {@code CallsWireTest}), {@code call_cmd}, {@code calls_setup}, {@code calls_bt} in, read leniently: a
 * field of the wrong type is absent.
 */
final class CallsWire {
    static final String WANT = "calls";
    /** Every {@code do} of call_cmd. */
    static final List<String> DOS = java.util.Arrays.asList("answer", "decline", "hangup", "dial", "tones", "mute");
    private static final Pattern NUMBER = Pattern.compile("[0-9+*#,;]{1,64}");
    private static final Pattern TONES = Pattern.compile("[0-9*#A-D]{1,32}");
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,32}");

    private CallsWire() {
    }

    /** {@code welcome.calls}: what this phone carries out now, how the voice can travel, its Bluetooth name. */
    static JSONObject welcome(Collection<String> can, boolean voiceOtsvet, String btName) throws JSONException {
        return welcome(CallsConsent.VOICE, can, voiceOtsvet, btName);
    }

    /**
     * {@code welcome.calls} by the computer's setting ("Three settings"): {@code off} says only that, with nothing in
     * {@code can}; {@code notify} only Decline; {@code voice} everything the phone can do, how the voice can travel
     * besides Bluetooth, and its Bluetooth name.
     */
    static JSONObject welcome(String mode, Collection<String> can, boolean voiceOtsvet, String btName)
            throws JSONException {
        JSONArray c = new JSONArray();
        boolean voice = CallsConsent.VOICE.equals(mode), notify = CallsConsent.NOTIFY.equals(mode);
        for (String d : DOS) if (can.contains(d) && (voice || (notify && d.equals("decline")))) c.put(d);
        JSONObject o = new JSONObject().put("v", 1).put("mode", voice ? mode : notify ? mode : CallsConsent.OFF)
                .put("can", c);
        if (!voice) return o;
        o.put("voice", voiceOtsvet ? new JSONArray().put("otsvet") : new JSONArray());
        if (btName != null && !btName.isEmpty()) o.put("bt_name", cut(btName, 248));
        return o;
    }

    /** {@code calls_setup} from the phone: asking; set with the welcome.calls of now; refused with why. */
    static JSONObject setupAsking() {
        return put(put(new JSONObject(), "t", "calls_setup"), "state", "asking");
    }

    static JSONObject setupSet(String mode, JSONObject calls) {
        return put(put(put(put(new JSONObject(), "t", "calls_setup"), "state", "set"), "mode", mode), "calls", calls);
    }

    static JSONObject setupRefused(String mode, String reason) {
        return put(put(put(put(new JSONObject(), "t", "calls_setup"), "state", "refused"), "mode", mode), "reason",
                reason);
    }

    /** The one line on a computer's back channel (PROTOCOL.md 4): the setting changed on the phone. */
    static JSONObject setupTold(String id, String name, String mode) {
        return put(put(put(put(new JSONObject(), "t", "calls_setup"), "id", id), "name", cut(name, 200)), "mode", mode);
    }

    /** The setting a computer's {@code calls_setup} wants, or null when it names none. */
    static String setupWant(JSONObject msg) {
        String w = text(msg, "want");
        return CallsConsent.OFF.equals(w) || CallsConsent.NOTIFY.equals(w) || CallsConsent.VOICE.equals(w) ? w : null;
    }

    /** {@code calls_bt} from the phone. */
    static JSONObject bt(String state) {
        return put(put(new JSONObject(), "t", "calls_bt"), "state", state);
    }

    static JSONObject btConfirm(int passkey) {
        return put(bt("confirm"), "passkey", passkey(passkey));
    }

    static JSONObject btConnected() {
        return put(bt("connected"), "hfp", true);
    }

    static JSONObject btFailed(String reason, String detail) {
        JSONObject o = put(bt("failed"), "reason", reason);
        return detail == null ? o : put(o, "detail", detail);
    }

    /** The phone asks the computer to begin the pairing: it answers with its adapter's address. */
    static JSONObject btPairPlease() {
        return put(put(new JSONObject(), "t", "calls_bt"), "do", "pair");
    }

    /** The six digits a pairing shows: Android hands the passkey over as a number, without its leading zeros. */
    static String passkey(int key) {
        return String.format(java.util.Locale.ROOT, "%06d", Math.abs(key) % 1_000_000);
    }

    private static final Pattern ADDR = Pattern.compile("[0-9A-F]{2}(:[0-9A-F]{2}){5}");

    /** A computer's {@code calls_bt}: {@code do} pair (with its adapter's address) or check. */
    static final class Bt {
        String what, addr, name;
    }

    static Bt bt(JSONObject msg) {
        Bt b = new Bt();
        b.what = text(msg, "do");
        b.addr = text(msg, "addr");
        if (b.addr != null && !ADDR.matcher(b.addr).matches()) b.addr = null;
        b.name = text(msg, "name");
        return b;
    }

    private static JSONObject put(JSONObject o, String key, Object value) {
        try {
            return o.put(key, value);
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** {@code calls}: all of them, every time. */
    static JSONObject calls(List<CallTracker.Call> calls, boolean muted) throws JSONException {
        JSONArray list = new JSONArray();
        for (CallTracker.Call c : calls) {
            if (list.length() == 8) break;
            JSONObject o = new JSONObject().put("id", c.id).put("state", c.state);
            if (c.end != null) o.put("end", c.end);
            if (c.dir != null) o.put("dir", c.dir);
            if (c.number != null) o.put("number", cut(c.number, 64));
            if (c.name != null) o.put("name", cut(c.name, 200));
            if (c.line != null) o.put("line", cut(c.line, 100));
            list.put(o);
        }
        return new JSONObject().put("t", "calls").put("calls", list).put("muted", muted);
    }

    /** At most {@code max} characters, never half of a pair. */
    private static String cut(String s, int max) {
        if (s.length() <= max) return s;
        int end = Character.isHighSurrogate(s.charAt(max - 1)) ? max - 1 : max;
        return s.substring(0, end);
    }

    /** {@code call_voice} {@code ready}: this end's port, the two keys, plain samples down. */
    static JSONObject voiceReady(String call, int port, byte[] keyDown, byte[] keyUp) {
        try {
            java.util.Base64.Encoder b = java.util.Base64.getEncoder();
            return new JSONObject().put("t", "call_voice").put("state", "ready").put("id", call).put("port", port)
                    .put("crypt", "aes-128-gcm").put("key", b.encodeToString(keyDown))
                    .put("key_up", b.encodeToString(keyUp))
                    .put("audio", new JSONObject().put("codec", "audio/pcm").put("rate", 16000).put("channels", 1)
                            .put("frame_ms", 20));
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static JSONObject voiceStopped(String reason) {
        try {
            return new JSONObject().put("t", "call_voice").put("state", "stopped").put("reason", reason);
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static JSONObject error(String code, String what, String detail) {
        try {
            JSONObject e = new JSONObject().put("t", "error").put("code", code).put("for", what);
            if (detail != null) e.put("detail", detail);
            return e;
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** A {@code call_cmd} as read; {@link #bad} says what is wrong with it, null when it can be carried out. */
    static final class Cmd {
        String what, id, number, tones;
        Boolean on;
        /** What is missing or malformed, in words for the computer; null for a whole command. */
        String bad;
    }

    static Cmd cmd(JSONObject msg) {
        Cmd c = new Cmd();
        c.what = text(msg, "do");
        c.id = text(msg, "id");
        if (c.id != null && !ID.matcher(c.id).matches()) c.id = null;
        c.number = text(msg, "number");
        c.tones = text(msg, "tones");
        Object on = msg.opt("on");
        if (on instanceof Boolean) c.on = (Boolean) on;
        if (c.what == null || !DOS.contains(c.what)) {
            c.bad = "unknown do";
        } else if ((c.what.equals("answer") || c.what.equals("decline") || c.what.equals("tones")) && c.id == null) {
            c.bad = "no call id";
        } else if (c.what.equals("dial") && (c.number == null || !NUMBER.matcher(c.number).matches())) {
            c.bad = "not a number to dial";
        } else if (c.what.equals("tones") && (c.tones == null || !TONES.matcher(c.tones).matches())) {
            c.bad = "not tones";
        } else if (c.what.equals("mute") && c.on == null) {
            c.bad = "mute needs on";
        }
        return c;
    }

    private static String text(JSONObject o, String key) {
        Object v = o.opt(key);
        return v instanceof String && !((String) v).isEmpty() ? (String) v : null;
    }
}
