// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Anonymous error reports to the developers' GlitchTip (as Luch's Reports and AutoReports): a crash of any thread is
 * kept on disk before the process goes and sent on the next start, a failure the app lives through ({@link Problems})
 * is kept and sent right away. An event carries the app's version, flavor and build, Android and the device model,
 * the state of the calls and the voice, the stack and the last log lines, all through {@link Scrub}. Only in a build
 * with a DSN ({@code OTSVET_DSN}), and unless the person turned it off on the main screen. At most once an hour per
 * failure and 30 a day.
 */
final class Reports {
    static final String PREF = "error_reports";
    private static final int MAX = 10;
    private static final int DAILY = 30;
    private static final long REPEAT_MS = TimeUnit.HOURS.toMillis(1);
    private static final long RETRY_MS = TimeUnit.MINUTES.toMillis(5);
    private static final int MAX_STACK = 12 * 1024;
    private static final int TIMEOUT_MS = 20_000;

    private static final ScheduledExecutorService WORKER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "otsvet-reports");
        t.setDaemon(true);
        return t;
    });
    private static volatile Context app;
    private static boolean retrying;

    private Reports() {
    }

    static boolean available() {
        return envelopeUrl(BuildConfig.REPORT_DSN) != null;
    }

    static boolean enabled(Context c) {
        return available() && Otsvet.prefs(c).getBoolean(PREF, true);
    }

    static void setEnabled(Context c, boolean on) {
        Otsvet.prefs(c).edit().putBoolean(PREF, on).apply();
        if (!on) for (File f : files(c)) f.delete();
        else kick(c);
    }

    /** Once per process: crashes recorded, the failures of {@link Problems} taken, what an earlier run kept sent. */
    static synchronized void install(Context context) {
        if (app != null) return;
        Context a = context.getApplicationContext();
        app = a;
        Thread.UncaughtExceptionHandler next = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                save(a, "crash", String.valueOf(e), e, t.getName());
            } catch (Throwable ignored) {
                // never let the report hide the crash
            }
            if (next != null) next.uncaughtException(t, e);
        });
        Problems.sink = (component, message, e) -> save(a, "error:" + component, message, e,
                Thread.currentThread().getName());
        kick(a);
    }

    // ---- keeping ----

    private static Scrub scrub(Context c) {
        List<String> names = new ArrayList<>();
        try {
            names.add(Otsvet.name(c).replace(" (dev)", ""));
            for (Gate.Computer g : ControlServer.gate(c).paired()) names.add(g.name);
        } catch (RuntimeException ignored) {
            // the names we could get
        }
        return new Scrub(names);
    }

    /** The calls' and the voice's state, short: what a fix needs to know of the moment. */
    private static JSONObject state(Context c) {
        JSONObject s = new JSONObject();
        try {
            s.put("flavor", BuildConfig.FLAVOR).put("build", BuildConfig.BUILD_TYPE)
                    .put("available_to_computers", Otsvet.enabled(c))
                    .put("service_running", OtsvetService.running);
            List<Gate.Computer> paired = ControlServer.gate(c).paired();
            s.put("computers_paired", paired.size());
            int connected = 0;
            for (Gate.Computer g : paired) if (Otsvet.connected(g.fp)) connected++;
            s.put("computers_connected", connected);
            CallsHub hub = Calls.existing();
            if (hub != null) {
                s.put("who_is_calling", hub.consent().who());
                VoiceLink v = hub.voiceLink();
                if (v != null) {
                    s.put("voice_over_otsvet", v.on()).put("voice_why_not", String.valueOf(v.why()))
                            .put("voice_state", String.valueOf(v.state()));
                }
            }
        } catch (JSONException | RuntimeException ignored) {
            // what we could get
        }
        return s;
    }

    private static synchronized void save(Context c, String kind, String what, Throwable e, String thread) {
        if (!enabled(c)) return;
        try {
            Scrub sc = scrub(c);
            String stack = e == null ? "" : sc.text(stackOf(e));
            if (stack.length() > MAX_STACK) stack = stack.substring(0, MAX_STACK);
            String message = sc.text(what == null ? "" : what);
            String signature = kind + "|" + shape(message) + "|" + firstFrames(stack);
            long now = System.currentTimeMillis();
            JSONArray log = new JSONArray();
            for (String l : Log.last()) log.put(sc.text(l));
            JSONObject st = state(c);
            for (java.util.Iterator<String> it = st.keys(); it.hasNext(); ) {
                String k = it.next();
                Object v = st.opt(k);
                if (v instanceof String) st.put(k, sc.text((String) v));
            }
            for (File f : files(c)) {
                JSONObject old = new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
                if (signature.equals(old.optString("signature"))) {
                    write(f, old.put("count", old.optInt("count", 1) + 1).put("last_time", now)
                            .put("log", log).put("state", st));
                    if (!kind.equals("crash")) kick(c);
                    return;
                }
            }
            JSONObject r = new JSONObject()
                    .put("id", UUID.randomUUID().toString())
                    .put("kind", kind)
                    .put("time", now)
                    .put("count", 1)
                    .put("what", message)
                    .put("thread", sc.text(thread))
                    .put("stack", stack)
                    .put("log", log)
                    .put("state", st)
                    .put("android", Build.VERSION.RELEASE)
                    .put("sdk", Build.VERSION.SDK_INT)
                    .put("manufacturer", Build.MANUFACTURER)
                    .put("model", Build.MODEL)
                    .put("hardware", Build.HARDWARE)
                    .put("signature", signature);
            write(new File(dir(c), String.format(Locale.ROOT, "%013d-%s.json", now, r.getString("id"))), r);
            File[] all = files(c);
            for (int i = 0; i < all.length - MAX; i++) all[i].delete();
            if (!kind.equals("crash")) kick(c);
        } catch (Throwable ex) {
            // Never a crash of its own (a regex this Android refuses, a full disk).
            android.util.Log.w(Log.TAG, "could not keep an error report", ex);
        }
    }

    /** Numbers that vary (counts, ports) out of the grouping: one failure, one issue. */
    static String shape(String message) {
        return message.replaceAll("\\d+", "#");
    }

    private static String stackOf(Throwable e) {
        StringWriter w = new StringWriter();
        e.printStackTrace(new PrintWriter(w));
        return w.toString();
    }

    private static String firstFrames(String stack) {
        StringBuilder b = new StringBuilder();
        int frames = 0;
        for (String line : stack.split("\n")) {
            String t = line.trim();
            if (t.startsWith("at ") && ++frames > 3) continue;
            if (!t.startsWith("at ") && b.length() > 0) continue;   // the head line only, not its message twice
            b.append(t.replaceAll("\\d+", "#")).append('\n');
        }
        return b.toString();
    }

    // ---- sending ----

    static void kick(Context c) {
        if (!enabled(c)) return;
        Context a = c.getApplicationContext();
        try {
            WORKER.execute(() -> run(a));
        } catch (RuntimeException ignored) {
            // the process is going: the next start sends it
        }
    }

    private static void run(Context a) {
        String url = envelopeUrl(BuildConfig.REPORT_DSN);
        if (url == null || !enabled(a)) return;
        boolean later = false;
        for (File f : files(a)) {
            JSONObject r;
            try {
                r = new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            } catch (IOException | JSONException e) {
                f.delete();
                continue;
            }
            long now = System.currentTimeMillis();
            int count = r.optInt("count", 1), sent = r.optInt("sent_count", 0);
            if (count <= sent || (sent > 0 && now - r.optLong("sent_at") < REPEAT_MS)) continue;
            if (!budget(a, now)) break;
            try {
                String id = UUID.randomUUID().toString().replace("-", "");
                int status = post(url, event(r, id, new Date(now)));
                if (status == 429 || status >= 500) {
                    later = true;
                    break;
                }
                // Sent, or refused for good: either way not again until it happens again.
                write(f, r.put("sent_count", count).put("sent_at", now));
                android.util.Log.i(Log.TAG, "error report " + (status < 300 ? "sent" : "refused " + status));
            } catch (IOException e) {
                later = true;
                break;
            } catch (JSONException e) {
                f.delete();
            }
        }
        synchronized (Reports.class) {
            if (later && !retrying) {
                retrying = true;
                WORKER.schedule(() -> {
                    synchronized (Reports.class) {
                        retrying = false;
                    }
                    run(a);
                }, RETRY_MS, TimeUnit.MILLISECONDS);
            }
        }
    }

    private static synchronized boolean budget(Context a, long now) {
        SharedPreferences p = Otsvet.prefs(a);
        long day = now / TimeUnit.DAYS.toMillis(1);
        int used = p.getLong("reports_day", -1) == day ? p.getInt("reports_used", 0) : 0;
        if (used >= DAILY) return false;
        p.edit().putLong("reports_day", day).putInt("reports_used", used + 1).apply();
        return true;
    }

    /** {@code https://key@host/path/<project>} to its envelope endpoint, with the key: "url key"; null if none. */
    static String envelopeUrl(String dsn) {
        if (dsn == null || dsn.trim().isEmpty()) return null;
        try {
            URI u = new URI(dsn.trim());
            String key = u.getRawUserInfo(), host = u.getHost(), path = u.getRawPath(), scheme = u.getScheme();
            if (key == null || host == null || path == null || !("https".equals(scheme) || "http".equals(scheme))) {
                return null;
            }
            int slash = path.lastIndexOf('/');
            String project = path.substring(slash + 1);
            if (project.isEmpty()) return null;
            return scheme + "://" + host + (u.getPort() > 0 ? ":" + u.getPort() : "") + path.substring(0, slash)
                    + "/api/" + project + "/envelope/ " + key.split(":", 2)[0];
        } catch (java.net.URISyntaxException e) {
            return null;
        }
    }

    static JSONObject event(JSONObject r, String id, Date now) throws JSONException {
        String kind = r.optString("kind", "error");
        boolean crash = kind.equals("crash");
        JSONObject st = r.optJSONObject("state") == null ? new JSONObject() : r.optJSONObject("state");
        JSONObject tags = new JSONObject().put("kind", kind).put("flavor", st.optString("flavor"))
                .put("build", st.optString("build")).put("sdk", String.valueOf(r.optInt("sdk")))
                .put("hardware", r.optString("hardware")).put("thread", r.optString("thread"));
        if (st.has("voice_over_otsvet")) tags.put("voice_over_otsvet", String.valueOf(st.opt("voice_over_otsvet")));
        JSONArray log = r.optJSONArray("log") == null ? new JSONArray() : r.optJSONArray("log");
        StringBuilder text = new StringBuilder();
        JSONArray crumbs = new JSONArray();
        for (int i = 0; i < log.length(); i++) {
            text.append(log.optString(i)).append('\n');
            if (i >= log.length() - 60) crumbs.put(new JSONObject().put("message", log.optString(i)).put("category", "log"));
        }
        JSONObject extra = new JSONObject().put("count", r.optInt("count", 1)).put("state", st)
                .put("log", text.toString())
                .put("first_time", iso(new Date(r.optLong("time", now.getTime()))));
        JSONObject e = new JSONObject()
                .put("event_id", id)
                .put("timestamp", iso(now))
                .put("level", crash ? "fatal" : "error")
                .put("logger", "otsvet.android")
                .put("platform", "java")
                .put("release", "otsvet-android@" + BuildConfig.VERSION_NAME)
                .put("fingerprint", new JSONArray().put(r.optString("signature", kind)))
                .put("tags", tags)
                .put("breadcrumbs", new JSONObject().put("values", crumbs))
                .put("contexts", new JSONObject()
                        .put("os", new JSONObject().put("name", "Android").put("version", r.optString("android")))
                        .put("device", new JSONObject().put("manufacturer", r.optString("manufacturer"))
                                .put("model", r.optString("model")).put("family", r.optString("hardware"))))
                .put("extra", extra);
        JSONArray values = StackParse.exceptions(r.optString("stack", ""));
        String what = r.optString("what", "");
        if (values.length() > 0) e.put("exception", new JSONObject().put("values", values));
        if (!crash || values.length() == 0) {
            e.put("message", new JSONObject().put("formatted", kind.replace("error:", "") + ": "
                    + (what.length() > 500 ? what.substring(0, 500) : what)));
        }
        return e;
    }

    private static int post(String urlAndKey, JSONObject event) throws IOException {
        int space = urlAndKey.lastIndexOf(' ');
        String url = urlAndKey.substring(0, space), key = urlAndKey.substring(space + 1);
        byte[] payload = event.toString().getBytes(StandardCharsets.UTF_8);
        String head = "{\"event_id\":\"" + event.optString("event_id") + "\",\"sent_at\":\"" + iso(new Date()) + "\"}\n"
                + "{\"type\":\"event\",\"length\":" + payload.length + "}\n";
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(head.getBytes(StandardCharsets.UTF_8));
        body.write(payload);
        body.write('\n');
        byte[] b = body.toByteArray();
        HttpURLConnection c = (HttpURLConnection) URI.create(url).toURL().openConnection();
        try {
            c.setConnectTimeout(TIMEOUT_MS);
            c.setReadTimeout(TIMEOUT_MS);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(b.length);
            c.setRequestProperty("Content-Type", "application/x-sentry-envelope");
            c.setRequestProperty("X-Sentry-Auth", "Sentry sentry_version=7, sentry_key=" + key
                    + ", sentry_client=otsvet-android/" + BuildConfig.VERSION_NAME);
            try (OutputStream out = c.getOutputStream()) {
                out.write(b);
            }
            int status = c.getResponseCode();
            InputStream in = status < 400 ? c.getInputStream() : c.getErrorStream();
            if (in != null) {
                try (InputStream s = in) {
                    byte[] buf = new byte[1024];
                    while (s.read(buf) > 0) {
                        // drained
                    }
                }
            }
            return status;
        } finally {
            c.disconnect();
        }
    }

    static String iso(Date d) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(d);
    }

    private static File dir(Context c) {
        File d = new File(c.getApplicationContext().getFilesDir(), "reports");
        d.mkdirs();
        return d;
    }

    private static File[] files(Context c) {
        File[] f = dir(c).listFiles((d, name) -> name.endsWith(".json"));
        if (f == null) return new File[0];
        Arrays.sort(f, (x, y) -> x.getName().compareTo(y.getName()));
        return f;
    }

    private static void write(File f, JSONObject o) throws IOException {
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(o.toString().getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        if (!tmp.renameTo(f)) throw new IOException("rename " + tmp);
    }
}
