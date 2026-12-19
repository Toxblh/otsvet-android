// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Takes out of a report's text what could tell who or where (Otsvet's crash.rs does the same on the computer):
 * phone numbers, names after "named"/"name:", ids and fingerprints, IP, MAC and Bluetooth addresses, e-mail, links,
 * and the names given here (the phone's, the paired computers'). Plain Java, for the JVM tests.
 */
final class Scrub {
    private static final Pattern URL = Pattern.compile("\\b[a-zA-Z][a-zA-Z0-9+.-]*://[^\\s\"'<>]+");
    private static final Pattern EMAIL = Pattern.compile("[\\w.%+-]+@[\\w-]+(\\.[\\w-]+)+");
    /** No back-reference: Android's ICU regex refuses one inside a repeat. */
    private static final Pattern MAC = Pattern.compile("(?<![0-9A-Fa-f])(?:[0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){5}"
            + "|[0-9A-Fa-f]{2}(?:_[0-9A-Fa-f]{2}){5}|[0-9A-Fa-f]{2}(?:-[0-9A-Fa-f]{2}){5})(?![0-9A-Fa-f:])");
    /** A UUID, or a hex run (with colons or dashes) of 16 digits or more holding a number: ids, fingerprints. */
    private static final Pattern ID = Pattern.compile("(?<![\\w:-])(?=[0-9A-Fa-f:-]*\\d)[0-9A-Fa-f](?:[0-9A-Fa-f:-]*[0-9A-Fa-f])?(?![\\w:-])");
    private static final Pattern IPV4 = Pattern.compile("(?<![\\d.])\\d{1,3}(\\.\\d{1,3}){3}(?![\\d.])");
    private static final Pattern IPV6 = Pattern.compile(
            "(?<![\\w:.])(?=[0-9a-fA-F:]*[0-9a-fA-F])[0-9a-fA-F]{0,4}(?::[0-9a-fA-F]{0,4}){2,7}(?![\\w:])");
    /** Digits with spaces, +, -, ( and ) between: a number when 5 digits or more. Not a port (":47820"). */
    private static final Pattern NUMBER = Pattern.compile("(?<![\\w.:])\\+?\\d[\\d ()+-]*\\d(?![\\w.:])");
    private static final Pattern NAMED = Pattern.compile("(?i)(\\bnamed |\\bname: |\\bname=)\\S.*");

    private final List<String> names = new ArrayList<>();

    Scrub(Iterable<String> names) {
        if (names == null) return;
        for (String n : names) {
            if (n == null) continue;
            String t = n.trim();
            if (t.length() >= 3 && !this.names.contains(t)) this.names.add(t);
        }
        this.names.sort((a, b) -> b.length() - a.length());
    }

    String text(String s) {
        if (s == null) return null;
        String out = s;
        for (String n : names) out = out.replaceAll("(?i)" + Pattern.quote(n), "<name>");
        out = URL.matcher(out).replaceAll("<url>");
        out = EMAIL.matcher(out).replaceAll("<email>");
        // Not a time (03:31:46): "::" or all eight groups.
        out = replace(IPV6, out, m -> m.contains("::") || m.chars().filter(ch -> ch == ':').count() >= 7 ? "<ip>" : null);
        out = replace(ID, out, m -> m.replaceAll("[^0-9A-Fa-f]", "").length() >= 16 ? "<id>" : null);
        out = MAC.matcher(out).replaceAll("<mac>");
        out = IPV4.matcher(out).replaceAll("<ip>");
        out = replace(NUMBER, out, m -> m.replaceAll("\\D", "").length() >= 5 ? "<n>" : null);
        StringBuilder b = new StringBuilder();
        for (String line : out.split("\n", -1)) {
            if (b.length() > 0) b.append('\n');
            Matcher m = NAMED.matcher(line);
            b.append(m.find() ? line.substring(0, m.start()) + m.group(1) + "<name>" : line);
        }
        return b.toString();
    }

    private interface Swap {
        String with(String match);
    }

    private static String replace(Pattern p, String s, Swap swap) {
        Matcher m = p.matcher(s);
        StringBuilder b = new StringBuilder();
        int last = 0;
        while (m.find()) {
            String w = swap.with(m.group());
            if (w == null) continue;
            b.append(s, last, m.start()).append(w);
            last = m.end();
        }
        return b.append(s.substring(last)).toString();
    }

    @Override
    public String toString() {
        return String.format(Locale.ROOT, "Scrub(%d names)", names.size());
    }
}
