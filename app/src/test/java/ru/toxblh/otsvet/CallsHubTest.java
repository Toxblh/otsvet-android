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

/**
 * A fake computer against the phone's side of PROTOCOL.md 5: who is told of calls, what it hears as the telephony
 * changes, and what each call_cmd of protocol/examples does on a fake telephony. The connection itself (TLS, the
 * hello) is ControlServer's.
 */
public class CallsHubTest {
    private static final CallTracker.Phone IDLE = CallTracker.Phone.IDLE, RINGING = CallTracker.Phone.RINGING,
            OFFHOOK = CallTracker.Phone.OFFHOOK;
    private static final String FP = "aa11", OTHER = "bb22";

    private static String code(JSONObject error) {
        return error == null ? null : error.optString("code") + " for " + error.optString("for");
    }

    @Test
    public void onlyAPairedComputerSwitchedOnOverTlsHearsOfCalls() throws Exception {
        CallsFakes.Rig r = new CallsFakes.Rig();
        r.paired.add(FP);
        r.paired.add(OTHER);
        CallsFakes.Computer pc = new CallsFakes.Computer();
        // Off for everyone at first: the welcome says only that, no pushes, no commands, no watching.
        assertTrue(CallsFakes.same(r.hub.welcome(FP, true),
                CallsFakes.example("welcome", "off").getJSONObject("calls")));
        CallsFakes.Computer setup = new CallsFakes.Computer();
        assertTrue("let in for the setup only", r.hub.joined(setup, FP, true, setup));
        r.hub.phone(RINGING);
        r.hub.phone(IDLE);
        assertTrue("off: not a word about a call", setup.got.isEmpty());
        r.hub.left(setup);
        assertEquals("not_allowed for call_cmd", code(r.hub.command(FP, true, CallsFakes.example("call_cmd", "dial"))));
        r.hub.refresh();
        assertNull("nobody listens: the telephony is not watched", r.watching);

        r.hub.set(FP, true);
        assertEquals(Boolean.TRUE, r.watching);
        JSONObject welcome = r.hub.welcome(FP, true);
        assertEquals("[\"answer\",\"decline\",\"hangup\",\"dial\",\"mute\"]", welcome.getJSONArray("can").toString());
        assertEquals("the experiment is off: no way for the voice but the phone's own", 0,
                welcome.getJSONArray("voice").length());
        assertEquals("voice", welcome.getString("mode"));
        // The same computer on the plain port, a stranger: nothing. Another paired computer: that it is off.
        assertNull(r.hub.welcome(FP, false));
        assertEquals("off", r.hub.welcome(OTHER, true).getString("mode"));
        assertEquals(0, r.hub.welcome(OTHER, true).getJSONArray("can").length());
        assertNull(r.hub.welcome("cc33", true));
        assertNull(r.hub.welcome(null, false));
        assertFalse(r.hub.joined(new Object(), FP, false, pc));
        assertFalse(r.hub.joined(new Object(), "cc33", true, pc));
        assertEquals("not_allowed for call_cmd", code(r.hub.command(OTHER, true, CallsFakes.example("call_cmd", "answer"))));
        assertEquals("not_allowed for call_cmd", code(r.hub.command(FP, false, CallsFakes.example("call_cmd", "answer"))));
        assertEquals("not_allowed for call_voice", code(r.hub.voice(OTHER, true)));
        assertTrue(pc.got.isEmpty());
        assertTrue(r.phone.did.isEmpty());

        assertTrue(r.hub.joined(pc, FP, true, pc));
        assertTrue("at once, what is up now", CallsFakes.same(pc.last(), CallsFakes.example("calls", "idle")));
    }

    @Test
    public void theComputerHearsEveryChangeAsTheExamplesSayIt() throws Exception {
        CallsFakes.Rig r = new CallsFakes.Rig().on(FP);
        r.consent.setWho(true);
        CallsFakes.Computer pc = new CallsFakes.Computer();
        r.hub.joined(pc, FP, true, pc);
        r.hub.line("SIM 1");
        r.hub.phone(RINGING);
        r.hub.identity("+15550100", "Alice Example");
        assertTrue(pc.last().toString(), CallsFakes.same(pc.last(), CallsFakes.example("calls", "ringing")));
        r.hub.phone(OFFHOOK);
        assertTrue(CallsFakes.same(pc.last(), CallsFakes.example("calls", "active")));
        r.hub.muted(true);
        assertTrue(CallsFakes.same(pc.last(), CallsFakes.example("calls", "active-muted")));
        r.hub.muted(false);
        r.hub.phone(IDLE);
        assertTrue(CallsFakes.same(pc.last(), CallsFakes.example("calls", "ended")));
        for (JSONObject m : pc.got) assertEquals(Collections.emptyList(), ProtocolSchema.errors("calls", m.toString()));

        // A computer that joins later is not told of calls that are over.
        CallsFakes.Computer late = new CallsFakes.Computer();
        r.hub.joined(late, FP, true, late);
        assertTrue(CallsFakes.same(late.last(), CallsFakes.example("calls", "idle")));
        // One that left hears no more.
        r.hub.left(pc);
        int heard = pc.got.size();
        r.hub.phone(RINGING);
        assertEquals(heard, pc.got.size());
        assertEquals(2, late.got.size());
    }

    /** Without "Show who is calling" a call is only a call, whatever the telephony knows. */
    @Test
    public void whoIsCallingIsToldOnlyWhenThePersonChoseSo() throws Exception {
        CallsFakes.Rig r = new CallsFakes.Rig().on(FP);
        CallsFakes.Computer pc = new CallsFakes.Computer();
        r.hub.joined(pc, FP, true, pc);
        r.hub.identity("+15550100", "Alice Example");
        r.hub.phone(RINGING);
        r.hub.identity("+15550100", "Alice Example");
        JSONObject call = pc.last().getJSONArray("calls").getJSONObject(0);
        assertFalse(call.has("number"));
        assertFalse(call.has("name"));
    }

    /** Every call_cmd example, sent by the fake computer, is carried out by the fake telephony or refused rightly. */
    @Test
    public void everyCommandExampleIsCarriedOutOrRefused() throws Exception {
        for (String name : CallsFakes.examples("call_cmd")) {
            JSONObject cmd = CallsFakes.example("call_cmd", name);
            // With call 1 ringing.
            CallsFakes.Rig ringing = new CallsFakes.Rig().on(FP);
            ringing.hub.phone(RINGING);
            String heard = code(ringing.hub.command(FP, true, cmd));
            // With call 1 answered.
            CallsFakes.Rig active = new CallsFakes.Rig().on(FP);
            active.hub.phone(RINGING);
            active.hub.phone(OFFHOOK);
            String inCall = code(active.hub.command(FP, true, cmd));
            // With no call at all.
            CallsFakes.Rig idle = new CallsFakes.Rig().on(FP);
            String noCall = code(idle.hub.command(FP, true, cmd));
            String got = heard + " " + ringing.phone.did + " | " + inCall + " " + active.phone.did + " | " + noCall + " "
                    + idle.phone.did;
            String none = "no_call for call_cmd []";
            String want;
            switch (name) {
                case "answer": want = "null [answer] | " + none + " | " + none; break;
                case "decline": want = "null [decline] | " + none + " | " + none; break;
                case "hangup": want = "null [hangup] | null [hangup] | " + none; break;
                case "hangup-all": want = "null [hangup] | null [hangup] | " + none; break;
                case "dial": want = "null [dial +15550123] | null [dial +15550123] | null [dial +15550123]"; break;
                // An Android phone never lists tones in can: only the dialer may send them.
                case "tones": want = "cannot for call_cmd [] | cannot for call_cmd [] | cannot for call_cmd []"; break;
                case "mute": want = "null [mute true] | null [mute true] | " + none; break;
                case "unmute": want = "null [mute false] | null [mute false] | " + none; break;
                default: throw new AssertionError("a new example, " + name + ": say here what it must do");
            }
            assertEquals(name, want, got);
        }
    }

    @Test
    public void whatTheComputerDidSaysHowTheCallEnded() throws Exception {
        CallsFakes.Rig r = new CallsFakes.Rig().on(FP);
        r.consent.setWho(true);
        CallsFakes.Computer pc = new CallsFakes.Computer();
        r.hub.joined(pc, FP, true, pc);
        r.hub.line("SIM 1");
        r.hub.phone(RINGING);
        r.hub.identity("+15550100", "Alice Example");
        assertNull(r.hub.command(FP, true, CallsFakes.example("call_cmd", "decline")));
        r.hub.phone(IDLE);
        assertTrue(pc.last().toString(), CallsFakes.same(pc.last(), CallsFakes.example("calls", "declined")));
        // The same call again, nobody answers: missed. Its id is 1 only in a tracker of its own.
        CallsFakes.Rig m = new CallsFakes.Rig().on(FP);
        m.consent.setWho(true);
        CallsFakes.Computer pc2 = new CallsFakes.Computer();
        m.hub.joined(pc2, FP, true, pc2);
        m.hub.line("SIM 1");
        m.hub.phone(RINGING);
        m.hub.identity("+15550100", "Alice Example");
        m.hub.phone(IDLE);
        assertTrue(CallsFakes.same(pc2.last(), CallsFakes.example("calls", "missed")));
        // A decline the telephony refused is not a decline.
        CallsFakes.Rig f = new CallsFakes.Rig().on(FP);
        f.phone.fail = "no_permission";
        CallsFakes.Computer pc3 = new CallsFakes.Computer();
        f.hub.joined(pc3, FP, true, pc3);
        f.hub.phone(RINGING);
        JSONObject refused = f.hub.command(FP, true, CallsFakes.example("call_cmd", "decline"));
        assertEquals("no_permission for call_cmd", code(refused));
        assertEquals(Collections.emptyList(), ProtocolSchema.errors("error", refused.toString()));
        f.hub.phone(IDLE);
        assertEquals("missed", pc3.last().getJSONArray("calls").getJSONObject(0).getString("end"));
    }

    @Test
    public void aComputerAsksToDialAndHearsItsCall() throws Exception {
        CallsFakes.Rig r = new CallsFakes.Rig().on(FP);
        CallsFakes.Computer pc = new CallsFakes.Computer();
        r.hub.joined(pc, FP, true, pc);
        assertNull(r.hub.command(FP, true, CallsFakes.example("call_cmd", "dial")));
        r.hub.phone(OFFHOOK);
        JSONObject call = pc.last().getJSONArray("calls").getJSONObject(0);
        assertEquals("the number it dialled is its own to hear, whatever the phone may read", "+15550123",
                call.getString("number"));
        assertEquals("out", call.getString("dir"));
        // What the phone can no longer do is refused, and the welcome no longer offers it.
        r.phone.can.remove("dial");
        assertEquals("cannot for call_cmd", code(r.hub.command(FP, true, CallsFakes.example("call_cmd", "dial"))));
        assertFalse(r.hub.welcome(FP, true).getJSONArray("can").toString().contains("dial"));
    }

    @Test
    public void switchingOffOrForgettingThePairingEndsIt() throws Exception {
        CallsFakes.Rig r = new CallsFakes.Rig().on(FP).on(OTHER);
        CallsFakes.Computer pc = new CallsFakes.Computer(), other = new CallsFakes.Computer();
        r.hub.joined(pc, FP, true, pc);
        r.hub.joined(other, OTHER, true, other);
        r.hub.set(FP, false);
        r.hub.phone(RINGING);
        assertEquals("switched off: told so, and not a word more", 2, pc.got.size());
        assertTrue(CallsFakes.same(pc.last(), CallsFakes.example("calls_setup", "set-off")));
        assertEquals(2, other.got.size());
        assertEquals("off", r.hub.welcome(FP, true).getString("mode"));
        // The other's pairing is forgotten on the phone: its switch goes with it, a later pairing starts off.
        r.paired.remove(OTHER);
        r.hub.phone(OFFHOOK);
        assertEquals(2, other.got.size());
        assertEquals("not_allowed for call_cmd", code(r.hub.command(OTHER, true, CallsFakes.example("call_cmd", "hangup"))));
        assertNull(r.hub.welcome(OTHER, true));
        r.paired.add(OTHER);
        assertEquals("off", r.hub.welcome(OTHER, true).getString("mode"));
        r.hub.refresh();
        assertEquals("nobody is left: the telephony is let be", Boolean.FALSE, r.watching);
    }

    /** The voice over Otsvet is not in this version: refused in words, never a pretended ready. */
    @Test
    public void voiceIsUnavailableInThisVersion() throws Exception {
        CallsFakes.Rig r = new CallsFakes.Rig().on(FP);
        r.hub.phone(OFFHOOK);
        JSONObject no = r.hub.voice(FP, true);
        assertEquals("voice_unavailable for call_voice", code(no));
        assertEquals(Collections.emptyList(), ProtocolSchema.errors("error", no.toString()));
        assertEquals(0, r.hub.welcome(FP, true).getJSONArray("voice").length());
        assertEquals("not_allowed for call_voice", code(r.hub.voice(FP, false)));
        r.hub.set(FP, "notify");
        assertEquals("not_allowed for call_voice", code(r.hub.voice(FP, true)));
    }

    /** What the hub logs of a call and of commands holds no digit of the number and no part of the name. */
    @Test
    public void theLogHoldsNoNumberAndNoName() throws Exception {
        CallsFakes.Rig r = new CallsFakes.Rig().on(FP);
        r.consent.setWho(true);
        CallsFakes.Computer pc = new CallsFakes.Computer();
        r.hub.joined(pc, FP, true, pc);
        r.hub.line("SIM 1");
        r.hub.phone(RINGING);
        r.hub.identity("+15550100", "Alice Example");
        r.hub.command(FP, true, CallsFakes.example("call_cmd", "answer"));
        r.hub.phone(OFFHOOK);
        r.hub.command(FP, true, CallsFakes.example("call_cmd", "mute"));
        r.hub.command(FP, true, CallsFakes.example("call_cmd", "tones"));
        r.hub.command(FP, true, CallsFakes.example("call_cmd", "hangup"));
        r.hub.phone(IDLE);
        r.hub.command(FP, true, CallsFakes.example("call_cmd", "dial"));
        r.hub.phone(OFFHOOK);
        r.phone.fail = "failed";
        r.hub.command(FP, true, CallsFakes.example("call_cmd", "dial"));
        r.hub.phone(IDLE);
        assertTrue("the log says something of every step: " + r.lines, r.lines.size() >= 10);
        String log = String.join("\n", r.lines);
        for (String secret : Arrays.asList("5550100", "555", "0100", "5550123", "0123", "Alice", "Example", "SIM 1")) {
            assertFalse(secret + " in the log:\n" + log, log.contains(secret));
        }
        // It still says what happened, by id, state and direction.
        assertTrue(log, log.contains("call 1 ringing in, a number of 8 digits, a name"));
        assertTrue(log, log.contains("dial a number of 8 digits from a computer: done"));
    }
}
