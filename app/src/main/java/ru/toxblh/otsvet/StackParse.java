// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A Java stack as printed to Sentry's exception values (from Luch's AutoReports). */
final class StackParse {
    private StackParse() {
    }

    // A class name: dotted (also R8's short ones like "y0.q1", which have no capital to go by), or a bare one ending
    // in Exception, Error or Throwable.
    private static final Pattern HEAD = Pattern.compile("^(?:Caused by: )?((?:[\\w$]+\\.)+[\\w$]+|[\\w$]*(?:Exception|"
            + "Error|Throwable))(?::\\s?(.*))?$");
    private static final Pattern FRAME = Pattern.compile("^at ([\\w$.<>]+)\\.([\\w$<>-]+)\\(([^)]*)\\)$");

    /**
     * A Java stack as printed ({@code printStackTrace}) to Sentry's exception values: the cause chain oldest first,
     * each with its frames oldest first, as Sentry wants them.
     */
    static JSONArray exceptions(String stack) throws JSONException {
        List<JSONObject> chain = new ArrayList<>();
        JSONObject current = null;
        List<JSONObject> frames = null;
        for (String raw : stack.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("...") || line.startsWith("Suppressed:")) continue;
            Matcher f = FRAME.matcher(line);
            if (f.matches()) {
                if (frames == null) continue;
                String module = f.group(1);
                String where = f.group(3);
                JSONObject frame = new JSONObject().put("module", module).put("function", f.group(2))
                        .put("in_app", module.startsWith("ru.toxblh.otsvet"));
                int colon = where.lastIndexOf(':');
                if (colon > 0) {
                    frame.put("filename", where.substring(0, colon));
                    try {
                        frame.put("lineno", Integer.parseInt(where.substring(colon + 1)));
                    } catch (NumberFormatException ignored) {
                        // "Unknown Source:3" and the like: the file is enough
                    }
                } else {
                    frame.put("filename", where);
                }
                frames.add(frame);
                continue;
            }
            Matcher h = HEAD.matcher(line);
            if (h.matches() && (current == null || line.startsWith("Caused by: "))) {
                if (current != null) close(current, frames);
                String type = h.group(1);
                int dot = type.lastIndexOf('.');
                current = new JSONObject().put("type", dot < 0 ? type : type.substring(dot + 1))
                        .put("value", h.group(2) == null ? "" : h.group(2));
                if (dot > 0) current.put("module", type.substring(0, dot));
                frames = new ArrayList<>();
                chain.add(current);
            }
        }
        if (current != null) close(current, frames);
        Collections.reverse(chain);   // printed outermost first; Sentry wants the cause first
        JSONArray out = new JSONArray();
        for (JSONObject c : chain) out.put(c);
        return out;
    }

    private static void close(JSONObject exception, List<JSONObject> frames) throws JSONException {
        if (frames == null || frames.isEmpty()) return;
        JSONArray f = new JSONArray();
        for (int i = frames.size() - 1; i >= 0; i--) f.put(frames.get(i));   // printed newest first
        exception.put("stacktrace", new JSONObject().put("frames", f));
    }
}
