// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.InetAddress;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Who may use this phone (PROTOCOL.md 3, Luch's 3a): the paired computers, known by their certificate, and what an
 * unknown one gets instead: the code on the phone, or nothing while it is banned or prompts are coming too often. A
 * computer chooses its own id and key, so refusals count against its key and against its address both. Plain logic
 * with an injectable clock and store: the JVM tests drive it through hours in milliseconds.
 */
final class Gate {
    interface Clock {
        long now();
    }

    /** Where the paired computers are kept (SharedPreferences on the phone, a field in tests). */
    interface Store {
        String load();

        void save(String json);
    }

    /** At most this many computers; the least recently used one goes. */
    static final int MAX_PAIRED = 10;
    /** Refusals (Deny on the phone, a wrong code) after which a computer is not asked about again for BAN_MS. */
    static final int STRIKES = 3;
    static final long BAN_MS = 60 * 60_000L;
    /** At most PROMPTS prompts in PROMPT_WINDOW_MS, whoever asks: a flood of new keys and addresses stays quiet. */
    static final int PROMPTS = 5;
    static final long PROMPT_WINDOW_MS = 10 * 60_000L;
    /** What a computer is told to wait while another prompt is up. */
    static final long BUSY_RETRY_MS = 30_000L;

    enum Verdict {
        /** Paired: go on without asking. */
        PAIRED,
        /** Unknown: show the code; {@link #promptEnded} must follow. */
        PROMPT,
        /** Refused too often lately: not asked about. */
        BANNED,
        /** Another prompt is up, or too many came lately. */
        BUSY
    }

    /** A paired computer: its certificate's fingerprint (hex), its hello's id and name, where it was last. */
    static final class Computer {
        final String fp, id, name;
        final long pairedAt;
        long usedAt;
        /** Its last address (text, without a zone), for the back channel when mDNS is quiet; may be null. */
        String host;

        Computer(String fp, String id, String name, long pairedAt, long usedAt) {
            this.fp = fp;
            this.id = id;
            this.name = name;
            this.pairedAt = pairedAt;
            this.usedAt = usedAt;
        }
    }

    /** Refusals counted for one key or address. */
    private static final class Strikes {
        int count;
        long since, bannedUntil;
    }

    private final Clock clock;
    private final Store store;
    private final Map<String, Computer> paired = new HashMap<>();
    private final Map<String, Strikes> strikes = new HashMap<>();
    private final ArrayDeque<Long> prompts = new ArrayDeque<>();
    private boolean prompting;

    Gate(Clock clock, Store store) {
        this.clock = clock;
        this.store = store;
        load();
    }

    /**
     * What to do with a computer whose certificate has fingerprint {@code fp}, from {@code address} (a peer key, see
     * {@link #peerKey}); {@code pairAgain}: its hello said {@code "pair":true} (it has no pin for this phone), so even a
     * paired one pairs again, under the same limits as a stranger. Its pairing stays meanwhile.
     */
    synchronized Verdict check(String fp, String address, boolean pairAgain) {
        long now = clock.now();
        Computer s = fp == null || pairAgain ? null : paired.get(fp);
        if (s != null) {
            s.usedAt = now;
            save();
            return Verdict.PAIRED;
        }
        if (banLeft(fp, address, now) > 0) return Verdict.BANNED;
        if (prompting) return Verdict.BUSY;
        while (!prompts.isEmpty() && now - prompts.peekFirst() >= PROMPT_WINDOW_MS) prompts.removeFirst();
        if (prompts.size() >= PROMPTS) return Verdict.BUSY;
        prompting = true;
        prompts.addLast(now);
        return Verdict.PROMPT;
    }

    /**
     * Another question for the phone's one prompt (a computer asking for more of the calls): true when it may be
     * shown now, and {@link #promptEnded} must follow. Not counted against PROMPTS: only paired computers ask these.
     */
    synchronized boolean takeCard() {
        if (prompting) return false;
        prompting = true;
        return true;
    }

    /** The prompt that {@link #check} or {@link #takeCard} allowed is gone (answered, closed or timed out). */
    synchronized void promptEnded() {
        prompting = false;
    }

    /** How long a refused computer should wait before asking again, in ms (0: it may ask now). */
    synchronized long retryMs(String fp, String address) {
        long now = clock.now();
        long ban = banLeft(fp, address, now);
        if (ban > 0) return ban;
        if (prompting) return BUSY_RETRY_MS;
        if (prompts.size() >= PROMPTS) return Math.max(0, prompts.peekFirst() + PROMPT_WINDOW_MS - now);
        return 0;
    }

    /** How long the ban on this key or address still holds, in ms (0: not banned). */
    synchronized long banMs(String fp, String address) {
        return Math.max(0, banLeft(fp, address, clock.now()));
    }

    /** The person said no, or the code was wrong: counts against the key and the address. */
    synchronized void strike(String fp, String address) {
        long now = clock.now();
        for (String key : keys(fp, address)) {
            Strikes s = strikes.get(key);
            if (s == null || now - s.since >= BAN_MS) {
                s = new Strikes();
                s.since = now;
                strikes.put(key, s);
            }
            if (++s.count >= STRIKES) {
                s.bannedUntil = now + BAN_MS;
                s.count = 0;
                s.since = now;
            }
        }
    }

    /**
     * Remembers a computer after its code was right; one key per computer id (a reinstalled one comes with a new
     * key), the least recently used dropped past {@link #MAX_PAIRED}.
     */
    synchronized void pair(String fp, String id, String name) {
        long now = clock.now();
        for (Iterator<Computer> i = paired.values().iterator(); i.hasNext(); ) {
            if (i.next().id.equals(id)) i.remove();
        }
        paired.put(fp, new Computer(fp, id, name, now, now));
        while (paired.size() > MAX_PAIRED) {
            Computer oldest = Collections.min(paired.values(), (a, b) -> Long.compare(a.usedAt, b.usedAt));
            paired.remove(oldest.fp);
        }
        save();
    }

    /** A paired computer came again: its name as its hello says it now, and where it came from. */
    synchronized void seen(String fp, String name, String host) {
        Computer c = paired.get(fp);
        if (c == null) return;
        boolean changed = host != null && !host.equals(c.host);
        c.host = host != null ? host : c.host;
        if (name != null && !name.isEmpty() && !name.equals(c.name)) {
            Computer renamed = new Computer(c.fp, c.id, name, c.pairedAt, c.usedAt);
            renamed.host = c.host;
            paired.put(fp, renamed);
            changed = true;
        }
        if (changed) save();
    }

    /** The paired computers, the most recently used first. */
    synchronized List<Computer> paired() {
        List<Computer> out = new ArrayList<>(paired.values());
        Collections.sort(out, (a, b) -> Long.compare(b.usedAt, a.usedAt));
        return out;
    }

    synchronized boolean isPaired(String fp) {
        return fp != null && paired.containsKey(fp);
    }

    synchronized Computer get(String fp) {
        return fp == null ? null : paired.get(fp);
    }

    synchronized void forget(String fp) {
        if (paired.remove(fp) != null) save();
    }

    private long banLeft(String fp, String address, long now) {
        long left = 0;
        for (String key : keys(fp, address)) {
            Strikes s = strikes.get(key);
            if (s != null) left = Math.max(left, s.bannedUntil - now);
        }
        return left;
    }

    private static List<String> keys(String fp, String address) {
        List<String> k = new ArrayList<>(2);
        if (fp != null) k.add("key:" + fp);
        if (address != null) k.add("ip:" + address);
        return k;
    }

    /**
     * Who an address is for the limits: an IPv4 or link-local address as it is, a global IPv6 one by its /64, which
     * one device has whole and changes addresses in.
     */
    static String peerKey(InetAddress a) {
        if (a == null) return null;
        byte[] b = a.getAddress();
        if (b.length == 4) return a.getHostAddress();
        boolean mapped = true;
        for (int i = 0; i < 10; i++) mapped &= b[i] == 0;
        if (mapped && (b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff) {
            return (b[12] & 0xff) + "." + (b[13] & 0xff) + "." + (b[14] & 0xff) + "." + (b[15] & 0xff);
        }
        if (a.isLinkLocalAddress()) return a.getHostAddress();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 8; i += 2) sb.append(Integer.toHexString((b[i] & 0xff) << 8 | (b[i + 1] & 0xff))).append(':');
        return sb.append(":/64").toString();
    }

    private void load() {
        try {
            String json = store.load();
            if (json == null || json.isEmpty()) return;
            JSONArray a = new JSONObject(json).optJSONArray("paired");
            for (int i = 0; a != null && i < a.length(); i++) {
                JSONObject p = a.getJSONObject(i);
                Computer s = new Computer(p.getString("fp"), p.optString("id"), p.optString("name"),
                        p.optLong("paired"), p.optLong("used"));
                String host = p.optString("host", "");
                s.host = host.isEmpty() ? null : host;
                paired.put(s.fp, s);
            }
        } catch (JSONException broken) {
            paired.clear();   // a damaged list pairs everyone again rather than trusting part of it
        }
    }

    private void save() {
        try {
            JSONArray a = new JSONArray();
            for (Computer s : paired.values()) {
                JSONObject o = new JSONObject().put("fp", s.fp).put("id", s.id).put("name", s.name)
                        .put("paired", s.pairedAt).put("used", s.usedAt);
                if (s.host != null) o.put("host", s.host);
                a.put(o);
            }
            store.save(new JSONObject().put("paired", a).toString());
        } catch (JSONException ignored) {
            // only strings and numbers go in
        }
    }
}
