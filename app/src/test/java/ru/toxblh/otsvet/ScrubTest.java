// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;
import java.util.Date;

public class ScrubTest {
    private final Scrub s = new Scrub(Arrays.asList("toxblh-book", "Pixel 10 Pro XL", "ab"));

    @Test
    public void numbersGoButCountsTimesPortsAndVersionsStay() {
        assertEquals("dial <n> then <n>, call 100 and 1234 at 03:31:46 on :47820, 1.0.0",
                s.text("dial +7 916 123-45-67 then 8(800)555-35-35, call 100 and 1234 at 03:31:46 on :47820, 1.0.0"));
        assertEquals("tel:+<n>", s.text("tel:+79161234567"));
    }

    @Test
    public void idsAddressesAndNamesGo() {
        assertEquals("phone <id>, pin <id>",
                s.text("phone 013df72c-5ba5-4ce6-a445-c7f1adab99d9, pin 9F:3A:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE"));
        assertEquals("to <ip>:47820 and [<ip>] via <mac>, <mac>",
                s.text("to 192.168.5.84:47820 and [fe80::1c2b:3aff:fe4d:5e6f] via 40:C7:3C:2A:25:37, 64_9D_38_BE_B7_AE"));
        assertEquals("<name> paired with <name> (dev), mail <email>, see <url>",
                s.text("toxblh-book paired with Pixel 10 Pro XL (dev), mail a.b@example.org, see https://x.org/a?t=1"));
        assertEquals("a call named <name>\nnext name: <name>", s.text("a call named Mum Smith\nnext name: Bob"));
        assertEquals("calls: call 5 ended out, a number of 3 digits, no name",
                s.text("calls: call 5 ended out, a number of 3 digits, no name"));
        assertEquals("at ru.toxblh.otsvet.CallsHub.voice(CallsHub.java:633)",
                s.text("at ru.toxblh.otsvet.CallsHub.voice(CallsHub.java:633)"));
    }

    @Test
    public void aDsnNamesTheEnvelopeAndTheKey() {
        assertEquals("https://glitch.example.org/api/2/envelope/ abc123",
                Reports.envelopeUrl("https://abc123@glitch.example.org/2"));
        assertNull(Reports.envelopeUrl(""));
        assertNull(Reports.envelopeUrl("glitch.example.org/2"));
    }

    @Test
    public void anEventCarriesTheStateTheLogAndTheStack() throws Exception {
        JSONObject r = new JSONObject().put("kind", "error:voice").put("what", "the voice over Otsvet did not start: x")
                .put("signature", "error:voice|x|").put("android", "17").put("sdk", 37).put("model", "Pixel")
                .put("manufacturer", "Google").put("state", new JSONObject().put("flavor", "full").put("build", "release"))
                .put("log", new JSONArray().put("03:31:46.546 I calls: one").put("03:31:47.000 W calls: two"))
                .put("stack", "java.lang.IllegalStateException: boom\n\tat ru.toxblh.otsvet.VoiceEngine.start(VoiceEngine.java:112)\n");
        JSONObject e = Reports.event(r, "0123456789abcdef0123456789abcdef", new Date(0));
        assertEquals("error", e.getString("level"));
        assertEquals("full", e.getJSONObject("tags").getString("flavor"));
        assertTrue(e.getJSONObject("extra").getString("log").contains("calls: two"));
        assertEquals(2, e.getJSONObject("breadcrumbs").getJSONArray("values").length());
        JSONObject ex = e.getJSONObject("exception").getJSONArray("values").getJSONObject(0);
        assertEquals("IllegalStateException", ex.getString("type"));
        assertTrue(ex.getJSONObject("stacktrace").getJSONArray("frames").getJSONObject(0).getBoolean("in_app"));
        assertEquals("voice: the voice over Otsvet did not start: x", e.getJSONObject("message").getString("formatted"));
        assertFalse(Reports.shape("sent 1759, heard 0").contains("1759"));
    }
}
