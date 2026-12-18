// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * The phone writes what protocol/examples says and reads what a computer sends (PROTOCOL.md 5). The examples are the
 * same files otsvet-linux's tests read and its otsvetd writes, so the two sides are held to one text.
 */
public class CallsWireTest {
    private static final String ALICE = "+15550100", NAME = "Alice Example", SIM = "SIM 1";

    private static void matches(String example, CallTracker t) throws Exception {
        JSONObject built = CallsWire.calls(t.take(), t.muted());
        assertEquals(built.toString(2), Collections.emptyList(), ProtocolSchema.errors("calls", built.toString()));
        JSONObject want = CallsFakes.example("calls", example);
        assertTrue(example + ": built " + built + ", the example is " + want, CallsFakes.same(built, want));
    }

    /** The phone rings from Alice on SIM 1: call 1. */
    private static CallTracker ringing() {
        CallTracker t = new CallTracker();
        t.line(SIM);
        t.phone(CallTracker.Phone.RINGING);
        t.identity(ALICE, NAME);
        return t;
    }

    /**
     * Every example of {@code calls} an Android phone can send is what the tracker and the wire make of the matching
     * telephony events. {@code dialing} and {@code held-and-waiting} are other phones': Android's public API tells an
     * app neither state.
     */
    @Test
    public void thePhoneBuildsEachExampleItCanSend() throws Exception {
        Set<String> built = new TreeSet<>();
        matches("idle", new CallTracker());
        built.add("idle");

        matches("ringing", ringing());
        built.add("ringing");

        CallTracker noNumber = new CallTracker(2);
        noNumber.phone(CallTracker.Phone.RINGING);
        matches("ringing-no-number", noNumber);
        built.add("ringing-no-number");

        CallTracker active = ringing();
        active.phone(CallTracker.Phone.OFFHOOK);
        matches("active", active);
        built.add("active");
        active.muted(true);
        matches("active-muted", active);
        built.add("active-muted");
        active.muted(false);
        active.phone(CallTracker.Phone.IDLE);
        matches("ended", active);
        built.add("ended");

        CallTracker out = new CallTracker(3);
        out.dialed("+15550123");
        out.phone(CallTracker.Phone.OFFHOOK);
        matches("outgoing", out);
        built.add("outgoing");

        CallTracker missed = ringing();
        missed.phone(CallTracker.Phone.IDLE);
        matches("missed", missed);
        built.add("missed");

        CallTracker declined = ringing();
        declined.declined();
        declined.phone(CallTracker.Phone.IDLE);
        matches("declined", declined);
        built.add("declined");

        Set<String> others = new TreeSet<>(Arrays.asList(CallsFakes.examples("calls")));
        others.removeAll(built);
        assertEquals("the examples no Android phone sends", new TreeSet<>(Arrays.asList("dialing", "held-and-waiting")),
                others);
    }

    @Test
    public void theWelcomeSaysWhatThePhoneCanDo() throws Exception {
        JSONObject calls = CallsWire.welcome(new HashSet<>(Arrays.asList("mute", "dial", "hangup", "decline", "answer")),
                false, "Pixel 8");
        JSONObject example = CallsFakes.example("welcome", "voice");
        assertTrue(calls + " against " + example.getJSONObject("calls"),
                CallsFakes.same(calls, example.getJSONObject("calls")));
        // Inside a whole welcome it validates, with the experiment on too and without a Bluetooth name.
        example.put("calls", CallsWire.welcome(Collections.singleton("mute"), true, null));
        assertEquals(Collections.emptyList(), ProtocolSchema.errors("welcome", example.toString()));
        assertFalse(example.getJSONObject("calls").has("bt_name"));
        assertEquals("[\"otsvet\"]", example.getJSONObject("calls").getJSONArray("voice").toString());
    }

    /** Every example of call_cmd reads as what it asks. */
    @Test
    public void everyCommandExampleIsRead() throws Exception {
        for (String name : CallsFakes.examples("call_cmd")) {
            CallsWire.Cmd c = CallsWire.cmd(CallsFakes.example("call_cmd", name));
            assertNull(name, c.bad);
            String read = c.what + (c.id == null ? "" : " id=" + c.id) + (c.number == null ? "" : " number=" + c.number)
                    + (c.tones == null ? "" : " tones=" + c.tones) + (c.on == null ? "" : " on=" + c.on);
            String want;
            switch (name) {
                case "answer": want = "answer id=1"; break;
                case "decline": want = "decline id=1"; break;
                case "hangup": want = "hangup id=1"; break;
                case "hangup-all": want = "hangup"; break;
                case "dial": want = "dial number=+15550123"; break;
                case "tones": want = "tones id=1 tones=12#"; break;
                case "mute": want = "mute on=true"; break;
                case "unmute": want = "mute on=false"; break;
                default: throw new AssertionError("a new example, " + name + ": say here what it must read as");
            }
            assertEquals(name, want, read);
        }
    }

    /** What the schema refuses is refused here too, in words; a field of the wrong type reads as absent. */
    @Test
    public void wrongCommandsAreNotCarriedOut() throws Exception {
        for (String name : new java.io.File(ProtocolSchema.DIR, "invalid/call_cmd").list()) {
            JSONObject bad = new JSONObject(new String(java.nio.file.Files.readAllBytes(
                    new java.io.File(ProtocolSchema.DIR, "invalid/call_cmd/" + name).toPath()), "UTF-8"));
            assertNotNull(name, CallsWire.cmd(bad).bad);
        }
        assertNotNull(CallsWire.cmd(new JSONObject("{\"t\":\"call_cmd\",\"do\":\"dial\",\"number\":15550123}")).bad);
        assertNotNull(CallsWire.cmd(new JSONObject("{\"t\":\"call_cmd\",\"do\":\"mute\",\"on\":\"yes\"}")).bad);
    }

    @Test
    public void errorsAreTheExamples() throws Exception {
        assertTrue(CallsFakes.same(CallsWire.error("no_call", "call_cmd", "That call is over."),
                CallsFakes.example("error", "call-no-call")));
        assertEquals(Collections.emptyList(), ProtocolSchema.errors("error",
                CallsWire.error("voice_unavailable", "call_voice", "words").toString()));
    }
}
