// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

/**
 * The control channel of PROTOCOL.md 2: TLS only, one JSON object per line. Each computer is known by its certificate:
 * a paired one gets the welcome at once, an unknown one pairs with the code shown on the phone (section 3). Then the
 * calls of section 5 ({@link CallsHub}). A thread per connection: computers are a handful.
 */
final class ControlServer {
    private static final int MAX_LINE = 64 * 1024;
    private static final int IDLE_MS = 30_000;
    private static final int PING_MS = 10_000;
    /** How long a computer has for its hello once the handshake is done. */
    private static final int HELLO_MS = 2_000;
    /** How long the code is up and the person has to type it on the computer (PROTOCOL.md 3: timeout, 60 s). */
    static final long CODE_MS = 60_000;
    /** What anyone may send before its hello was answered. */
    private static final List<String> FREE = java.util.Arrays.asList("hello", "ping", "pong", "bye", "error");
    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor();

    private final Context context;
    private final Set<Socket> open = java.util.Collections.newSetFromMap(new ConcurrentHashMap<>());
    /** The connections of paired computers, each with its computer's fingerprint. */
    private static final java.util.Map<Socket, String> WELCOMED = new ConcurrentHashMap<>();
    private SSLServerSocket socket;
    private volatile boolean running;
    private Identity identity;
    /** The port listened on, 0 while there is none. */
    static volatile int port;

    /** Who is paired; one per process. */
    private static volatile Gate gate;

    static Gate gate(Context context) {
        Gate g = gate;
        if (g != null) return g;
        synchronized (ControlServer.class) {
            if (gate == null) {
                android.content.SharedPreferences prefs =
                        context.getApplicationContext().getSharedPreferences("otsvet_pairs", Context.MODE_PRIVATE);
                gate = new Gate(System::currentTimeMillis, new Gate.Store() {
                    @Override
                    public String load() {
                        return prefs.getString("gate", "");
                    }

                    @Override
                    public void save(String json) {
                        prefs.edit().putString("gate", json).apply();
                    }
                });
            }
            return gate;
        }
    }

    ControlServer(Context context) {
        this.context = context.getApplicationContext();
    }

    /** Listens on {@link Otsvet#PORT}, or any free port when it is taken; returns the port, or -1. */
    int start() {
        try {
            identity = Identity.load(context, Identity.ALIAS);
            SSLServerSocket ss = listen(Otsvet.PORT);
            if (ss == null) ss = listen(0);
            ss.setNeedClientAuth(true);
            ss.setEnabledProtocols(tls12and13(ss.getSupportedProtocols()));
            socket = ss;
        } catch (IOException | java.security.GeneralSecurityException | RuntimeException e) {
            Log.w("listen failed", e);
            return -1;
        }
        running = true;
        port = socket.getLocalPort();
        SSLServerSocket bound = socket;
        Thread accept = new Thread(() -> acceptLoop(bound), "otsvet-accept");
        accept.setDaemon(true);
        accept.start();
        Log.i("listening on TLS port " + port);
        return port;
    }

    /** A TLS server socket on {@code p} of both families, null when that port is taken. */
    private SSLServerSocket listen(int p) throws IOException, java.security.GeneralSecurityException {
        SSLServerSocket ss = (SSLServerSocket) identity.tls().getServerSocketFactory().createServerSocket();
        ss.setReuseAddress(true);
        try {
            // :: with IPV6_V6ONLY off, as Android's sockets are: IPv4 and IPv6 on the same port.
            ss.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[16]), p));
        } catch (SocketException e) {
            String m = String.valueOf(e.getMessage());
            if (p != 0 && (m.contains("EADDRINUSE") || m.contains("in use"))) {
                ss.close();
                return null;
            }
            if (ss.isBound()) throw e;
            ss.bind(new InetSocketAddress(p));   // no IPv6 here
        }
        return ss;
    }

    /** TLS 1.2 and 1.3 of what the system has; nothing older (PROTOCOL.md 2). */
    static String[] tls12and13(String[] supported) {
        List<String> out = new ArrayList<>();
        for (String p : supported) if (p.equals("TLSv1.2") || p.equals("TLSv1.3")) out.add(p);
        return out.toArray(new String[0]);
    }

    void stop() {
        running = false;
        port = 0;
        try {
            if (socket != null) socket.close();
        } catch (IOException ignored) {
        }
        // Not on the caller's thread: closing a TLS socket sends its close_notify, network on the main thread.
        List<Socket> left = new ArrayList<>(open);
        if (left.isEmpty()) return;
        Thread t = new Thread(() -> {
            for (Socket s : left) closeQuietly(s);
        }, "otsvet-close");
        t.setDaemon(true);
        t.start();
    }

    private void acceptLoop(ServerSocket server) {
        while (running) {
            try {
                Socket s = server.accept();
                open.add(s);
                Thread t = new Thread(() -> serve(s), "otsvet-conn");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                if (running) Log.w("accept: " + e);
            }
        }
    }

    /** Whether the hello lists {@code what} in its "want". */
    static boolean wants(JSONObject hello, String what) {
        JSONArray want = hello.optJSONArray("want");
        for (int i = 0; want != null && i < want.length(); i++) if (what.equals(want.optString(i))) return true;
        return false;
    }

    private void serve(Socket s) {
        String address = Gate.peerKey(s.getInetAddress());
        String host = s.getInetAddress().getHostAddress();
        Conn conn = null;
        String name = null;
        boolean welcomed = false;
        String peerFp = null;
        try {
            s.setTcpNoDelay(true);
            // A client that never finishes the handshake does not keep a thread.
            s.setSoTimeout(5_000);
            SSLSocket tls = (SSLSocket) s;
            tls.startHandshake();
            byte[] fpBytes;
            try {
                fpBytes = Identity.fingerprint((java.security.cert.X509Certificate) tls.getSession().getPeerCertificates()[0]);
            } catch (java.security.cert.CertificateEncodingException | ClassCastException e) {
                throw new IOException("unreadable certificate", e);
            }
            String fp = Pairing.hex(fpBytes);
            s.setSoTimeout(HELLO_MS);
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            OutputStream out = s.getOutputStream();
            conn = new Conn(out);
            int pings = 0;
            long lastHeard = System.currentTimeMillis();
            while (running) {
                String line;
                try {
                    line = readLine(in);
                } catch (SocketTimeoutException quiet) {
                    if (!welcomed) break;   // no hello within 2 s
                    if (System.currentTimeMillis() - lastHeard > IDLE_MS) break;
                    send(out, new JSONObject().put("t", "ping").put("n", ++pings));
                    continue;
                }
                if (line == null) break;
                lastHeard = System.currentTimeMillis();
                if (line.isEmpty()) continue;
                JSONObject msg;
                try {
                    msg = new JSONObject(line);
                } catch (JSONException bad) {
                    send(out, new JSONObject().put("t", "error").put("code", "bad").put("detail", "not JSON"));
                    continue;
                }
                String t = msg.optString("t");
                if (!welcomed && !FREE.contains(t)) {
                    send(out, CallsWire.error("not_allowed", t.matches("[a-z_]+") ? t : "unknown", "hello first"));
                    continue;
                }
                switch (t) {
                    case "hello": {
                        if (welcomed) break;   // one hello per connection
                        if (msg.optInt("v", 0) != Otsvet.VERSION) {
                            send(out, new JSONObject().put("t", "error").put("code", "bad").put("for", "hello")
                                    .put("detail", "this phone speaks v" + Otsvet.VERSION));
                            return;
                        }
                        String id = msg.optString("id", "");
                        name = cut(msg.optString("name", ""), 200);
                        if (name.isEmpty()) name = address;
                        if (msg.optBoolean("probe")) {
                            // Who is there: the welcome without calls, and nothing kept (PROTOCOL.md 2).
                            send(out, welcome(Otsvet.id(context), Otsvet.name(context), Otsvet.model(), Otsvet.APP,
                                    null));
                            Log.i("probe from " + address);
                            return;
                        }
                        if (id.isEmpty()) {
                            send(out, CallsWire.error("bad", "hello", "a hello needs an id"));
                            return;
                        }
                        if (!admit(s, in, out, fpBytes, fp, id, name, address, msg.optBoolean("pair"))) return;
                        s.setSoTimeout(PING_MS);
                        gate(context).seen(fp, name, host);
                        CallsHub calls = Calls.hub(context);
                        send(out, welcome(Otsvet.id(context), Otsvet.name(context), Otsvet.model(), Otsvet.APP,
                                calls == null ? null : calls.welcome(fp, true)));
                        welcomed = true;
                        // A paired computer that asks hears of calls from now on, or, while off, may set them up.
                        if (calls != null && wants(msg, CallsWire.WANT)) calls.joined(conn, fp, true, conn::send);
                        peerFp = fp;
                        WELCOMED.put(s, fp);
                        Otsvet.connected(fp, true);
                        Log.i("hello from a computer at " + address + " app=" + cut(msg.optString("app"), 60)
                                + (wants(msg, CallsWire.WANT) ? ", wants calls" : ""));
                        break;
                    }
                    case "ping":
                        send(out, new JSONObject().put("t", "pong").put("n", msg.optInt("n")));
                        break;
                    case "pong":
                        break;
                    case "error":
                        // The computer's answer to something of ours: answering it would only bounce errors back.
                        Log.i("the computer says: error " + cut(msg.optString("code"), 40) + " for "
                                + cut(msg.optString("for"), 40));
                        break;
                    case "call_cmd":
                    case "calls_setup":
                    case "calls_bt":
                    case "contacts":
                    case "call_voice": {
                        JSONObject no = calls(conn, fp, name, host, t, msg);
                        if (no != null) send(out, no);
                        break;
                    }
                    case "bye":
                        return;
                    default:
                        send(out, new JSONObject().put("t", "error").put("code", "unknown")
                                .put("for", t.matches("[a-z_]+") ? t : "unknown"));
                        break;
                }
            }
        } catch (IOException | JSONException e) {
            Log.i("connection from " + address + " ended: " + e.getClass().getSimpleName());
        } finally {
            open.remove(s);
            WELCOMED.remove(s);
            closeQuietly(s);
            if (conn != null) {
                CallsHub calls = Calls.hub(context);
                if (calls != null) calls.left(conn);
            }
            if (peerFp != null) Otsvet.connected(peerFp, false);
        }
    }

    /**
     * Forgets a computer: its pairing goes, and its connections end, so that it hears at once (coming back, it is
     * asked to pair) and does not go on as paired with a phone that answers it nothing.
     */
    static void forget(Context context, String fp) {
        gate(context).forget(fp);
        // A TLS socket's closing writes to the network: not on the main thread.
        new Thread(() -> {
            for (java.util.Map.Entry<Socket, String> e : WELCOMED.entrySet()) {
                if (e.getValue().equals(fp)) closeQuietly(e.getKey());
            }
        }, "otsvet-forget").start();
    }

    /** A calls message (PROTOCOL.md 5) from a paired computer: the error to answer with, or null. */
    private JSONObject calls(Conn conn, String fp, String name, String host, String t, JSONObject msg) {
        CallsHub calls = Calls.hub(context);
        if (calls == null) return CallsWire.error("not_allowed", t, "This device makes no phone calls.");
        switch (t) {
            case "call_cmd":
                return calls.command(fp, true, msg);
            case "calls_setup":
                return calls.setup(conn, fp, true, name, msg);
            case "calls_bt": {
                JSONObject no = calls.bt(conn, fp, true, msg);
                if (no == null) Calls.ticking(calls);
                return no;
            }
            case "contacts":
                return calls.contacts(conn, fp, true, msg);
            default:
                return calls.voice(conn, fp, true, host, msg);
        }
    }

    /**
     * The welcome (schema welcome): {@code model} and {@code app} may be null (left out), {@code calls} null for
     * anyone who hears nothing about calls (a probe, a phone without telephony).
     */
    static JSONObject welcome(String id, String name, String model, String app, JSONObject calls) throws JSONException {
        JSONObject w = new JSONObject().put("t", "welcome").put("v", Otsvet.VERSION).put("id", id)
                .put("name", cut(name, 200));
        if (model != null) w.put("model", model);
        if (app != null) w.put("app", app);
        if (calls != null) w.put("calls", calls);
        return w;
    }

    // ---- pairing (PROTOCOL.md 3) ----

    /**
     * A computer's way in: paired, or paired now with the code shown on the phone. False: refused (and told why);
     * the connection is then closed by the caller.
     */
    private boolean admit(Socket s, BufferedReader in, OutputStream out, byte[] fpBytes, String fp, String id,
            String name, String address, boolean pairAgain) throws IOException, JSONException {
        Gate g = gate(context);
        Gate.Verdict v = g.check(fp, address, pairAgain);
        if (v == Gate.Verdict.PAIRED) return true;
        if (v != Gate.Verdict.PROMPT) {
            Log.i("pairing from " + address + " not asked: " + v);
            refuse(out, v == Gate.Verdict.BANNED ? "banned" : "busy", g.retryMs(fp, address));
            return false;
        }
        LinkedBlockingQueue<String> answers = new LinkedBlockingQueue<>();
        AtomicBoolean ended = new AtomicBoolean();
        // The next computer may be asked about as soon as the person has answered, not once this thread notices.
        Runnable endPrompt = () -> {
            if (ended.compareAndSet(false, true)) g.promptEnded();
        };
        PairPrompt prompt = null;
        try {
            String code = Pairing.newCode();
            // The rounds wait on the computer: Deny on the phone ends them from the prompt's thread.
            prompt = PairPrompt.code(context, name, code, new PairPrompt.Answer() {
                @Override
                public void allow() {
                }

                @Override
                public void deny() {
                    g.strike(fp, address);
                    stopAsking("denied");
                }

                @Override
                public void close() {
                    stopAsking("dismissed");
                }

                private void stopAsking(String reason) {
                    endPrompt.run();
                    answers.add(reason);
                    WRITER.execute(() -> {
                        refuseQuietly(out, reason);
                        closeQuietly(s);
                    });
                }
            });
            send(out, new JSONObject().put("t", "pair").put("step", "code").put("digits", Pairing.DIGITS));
            boolean right;
            try {
                right = rounds(s, in, out, new Pairing(Pairing.PHONE, code, fpBytes, identity.fingerprint));
            } catch (SocketTimeoutException slow) {
                if (!answers.isEmpty()) return false;
                refuse(out, "timeout", 0);
                return false;
            }
            if (!answers.isEmpty()) return false;   // denied on the phone meanwhile
            if (!right) {
                g.strike(fp, address);
                endPrompt.run();
                refuse(out, "wrong_code", g.banMs(fp, address));   // retry_s only when this refusal banned it
                return false;
            }
            g.pair(fp, id, name);
            send(out, new JSONObject().put("t", "paired"));
            Log.i("paired with a computer at " + address);
            Otsvet.changed();
            return true;
        } catch (IOException e) {
            if (!answers.isEmpty()) return false;   // denied or closed on the phone: already told
            throw e;
        } finally {
            endPrompt.run();   // first: whoever sees the prompt gone may ask at once
            if (prompt != null) prompt.dismiss();
        }
    }

    /** The code check, one round per digit, the computer opening first (Pairing). */
    private static boolean rounds(Socket s, BufferedReader in, OutputStream out, Pairing p)
            throws IOException, JSONException {
        for (int r = 0; r < Pairing.DIGITS; r++) {
            // The first commitment comes when the person has typed the code; the rest follow at once.
            s.setSoTimeout(r == 0 ? (int) CODE_MS : 5_000);
            JSONObject c = expect(in, out, "pair_commit", r);
            send(out, new JSONObject().put("t", "pair_commit").put("round", r).put("c", p.commit(r)));
            JSONObject o = expect(in, out, "pair_open", r);
            if (!p.check(r, c.optString("c"), o.optString("n"))) return false;
            send(out, new JSONObject().put("t", "pair_open").put("round", r).put("n", p.open(r)));
        }
        return true;
    }

    /** The next pairing message, which must be {@code type} for {@code round}; pings are answered on the way. */
    private static JSONObject expect(BufferedReader in, OutputStream out, String type, int round)
            throws IOException, JSONException {
        while (true) {
            String line = readLine(in);
            if (line == null) throw new IOException("the computer left while pairing");
            if (line.isEmpty()) continue;
            JSONObject m = new JSONObject(line);
            String t = m.optString("t");
            if (t.equals("ping")) {
                send(out, new JSONObject().put("t", "pong").put("n", m.optInt("n")));
                continue;
            }
            if (t.equals(type) && m.optInt("round", -1) == round) return m;
            throw new IOException("pairing: expected " + type + " " + round + ", got another message");
        }
    }

    /** {"t":"pair_refused"}: why the computer is not let in, and when it may ask again. */
    static JSONObject refusal(String reason, long retryMs) throws JSONException {
        JSONObject m = new JSONObject().put("t", "pair_refused").put("reason", reason);
        if (retryMs > 0) m.put("retry_s", (retryMs + 999) / 1000);
        if (retryMs > 0 && reason.equals("banned")) {
            m.put("detail", "refused too often: not asked about for " + (retryMs + 59_999) / 60_000 + " min");
        } else if (reason.equals("busy")) {
            m.put("detail", "the phone is asking about something else, or was asked too often lately");
        }
        return m;
    }

    private static void refuse(OutputStream out, String reason, long retryMs) throws IOException, JSONException {
        Log.i("pairing refused: " + reason + (retryMs > 0 ? ", retry in " + retryMs / 1000 + " s" : ""));
        send(out, refusal(reason, retryMs));
    }

    private static void refuseQuietly(OutputStream out, String reason) {
        try {
            refuse(out, reason, 0);
        } catch (IOException | JSONException ignored) {
            // gone already
        }
    }

    /** A line of at most MAX_LINE characters; longer ones end the connection. */
    private static String readLine(BufferedReader in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') return sb.toString();
            if (c != '\r') sb.append((char) c);
            if (sb.length() > MAX_LINE) throw new IOException("line too long");
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static String cut(String s, int max) {
        if (s == null) return "";
        s = s.trim();
        return s.length() <= max ? s : s.substring(0, max);
    }

    /** One connection's way back to its computer: writes go to a thread of their own (callers may be on main). */
    private static final class Conn {
        private final OutputStream out;

        Conn(OutputStream out) {
            this.out = out;
        }

        void send(JSONObject msg) {
            WRITER.execute(() -> {
                try {
                    ControlServer.send(out, msg);
                } catch (IOException ignored) {
                    // the connection is going; its reader ends it
                }
            });
        }
    }

    private static void send(OutputStream out, JSONObject msg) throws IOException {
        synchronized (out) {
            out.write((msg.toString() + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }

    private static void closeQuietly(Socket s) {
        try {
            s.close();
        } catch (IOException ignored) {
        }
    }
}
