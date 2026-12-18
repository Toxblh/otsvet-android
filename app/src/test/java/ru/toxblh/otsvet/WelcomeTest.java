// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Collections;

/**
 * The welcome as the phone sends it (PROTOCOL.md 2, 5): each example of protocol/examples/welcome is what
 * ControlServer builds for the same state, a computer's hellos are read as they mean, and a refused pairing says why.
 */
public class WelcomeTest {
    private static final String ID = "8822c1f2-1111-4222-8333-944455556666", FP = "aa11";

    private static void same(String example, JSONObject built) throws Exception {
        assertEquals(built.toString(2), Collections.emptyList(), ProtocolSchema.errors("welcome", built.toString()));
        JSONObject want = CallsFakes.example("welcome", example);
        assertTrue(example + ": built " + built + ", the example is " + want, CallsFakes.same(built, want));
    }

    @Test
    public void everyWelcomeExampleIsWhatThePhoneBuilds() throws Exception {
        // A probe: who is there, nothing of calls.
        same("probe", ControlServer.welcome(ID, "Pixel 8", null, null, null));
        // A paired computer that the person has not switched on: that it is off, so that it can offer the setup.
        CallsFakes.Rig r = new CallsFakes.Rig();
        r.paired.add(FP);
        r.hub.btName("Pixel 8");
        same("off", ControlServer.welcome(ID, "Pixel 8", null, null, r.hub.welcome(FP, true)));
        // Switched on for calls: everything this phone does, the voice over Bluetooth only.
        r.hub.set(FP, "voice");
        same("voice", ControlServer.welcome(ID, "Pixel 8", "Pixel 8", "otsvet-android/0.1.0",
                r.hub.welcome(FP, true)));
        // A stranger hears nothing about calls at all.
        assertFalse(ControlServer.welcome(ID, "Pixel 8", "Pixel 8", Otsvet.APP, r.hub.welcome("cc33", true))
                .has("calls"));
        for (String n : CallsFakes.examples("welcome")) {
            assertEquals(n, Collections.emptyList(),
                    ProtocolSchema.errors("welcome", CallsFakes.example("welcome", n).toString()));
        }
    }

    @Test
    public void aLongNameIsCutToTheSchemas() throws Exception {
        StringBuilder name = new StringBuilder();
        for (int i = 0; i < 300; i++) name.append('x');
        JSONObject w = ControlServer.welcome(ID, name.toString(), "m", "a", null);
        assertEquals(200, w.getString("name").length());
        assertEquals(Collections.emptyList(), ProtocolSchema.errors("welcome", w.toString()));
    }

    @Test
    public void theHellosAreReadAsTheyMean() throws Exception {
        JSONObject calls = CallsFakes.example("hello", "calls");
        assertTrue(ControlServer.wants(calls, "calls"));
        assertFalse(calls.optBoolean("pair"));
        JSONObject pair = CallsFakes.example("hello", "pair");
        assertTrue(pair.optBoolean("pair"));
        assertTrue(ControlServer.wants(pair, "calls"));
        JSONObject probe = CallsFakes.example("hello", "probe");
        assertTrue(probe.optBoolean("probe"));
        assertFalse(ControlServer.wants(probe, "calls"));
        for (String n : CallsFakes.examples("hello")) {
            JSONObject h = CallsFakes.example("hello", n);
            assertEquals(n, Collections.emptyList(), ProtocolSchema.errors("hello", h.toString()));
            assertEquals(n, Otsvet.VERSION, h.getInt("v"));
        }
    }

    @Test
    public void aRefusalSaysWhyAndWhen() throws Exception {
        JSONObject banned = ControlServer.refusal("banned", 3_000_000);
        assertEquals("pair_refused", banned.getString("t"));
        assertEquals(3000, banned.getInt("retry_s"));
        assertTrue(banned.getString("detail").contains("50 min"));
        JSONObject busy = ControlServer.refusal("busy", 30_000);
        assertEquals(30, busy.getInt("retry_s"));
        JSONObject wrong = ControlServer.refusal("wrong_code", 0);
        assertFalse(wrong.has("retry_s"));
        assertFalse(wrong.has("detail"));
    }

    @Test
    public void onlyTls12And13() {
        assertEquals("[TLSv1.2, TLSv1.3]", java.util.Arrays.toString(ControlServer.tls12and13(
                new String[]{"SSLv3", "TLSv1", "TLSv1.1", "TLSv1.2", "TLSv1.3"})));
    }
}
