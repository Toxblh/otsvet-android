// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.net.InetAddress;

/** Who may pair and who is paired (PROTOCOL.md 3): the limits, the bans, at most ten, kept across a restart. */
public class GateTest {
    private long now = 1_700_000_000_000L;
    private final CallsFakes.Memory store = new CallsFakes.Memory();
    private Gate gate = new Gate(() -> now, store);

    @Test
    public void aStrangerIsAskedOnceAtATime() {
        assertEquals(Gate.Verdict.PROMPT, gate.check("k1", "10.0.0.2", false));
        assertEquals(Gate.Verdict.BUSY, gate.check("k2", "10.0.0.3", false));
        assertEquals(Gate.BUSY_RETRY_MS, gate.retryMs("k2", "10.0.0.3"));
        gate.promptEnded();
        assertEquals(Gate.Verdict.PROMPT, gate.check("k2", "10.0.0.3", false));
    }

    @Test
    public void atMostFivePromptsInTenMinutes() {
        for (int i = 0; i < Gate.PROMPTS; i++) {
            assertEquals(Gate.Verdict.PROMPT, gate.check("k" + i, "10.0.0." + i, false));
            gate.promptEnded();
        }
        assertEquals(Gate.Verdict.BUSY, gate.check("kx", "10.0.0.99", false));
        now += Gate.PROMPT_WINDOW_MS;
        assertEquals(Gate.Verdict.PROMPT, gate.check("kx", "10.0.0.99", false));
    }

    @Test
    public void threeRefusalsBanTheKeyAndTheAddressForAnHour() {
        for (int i = 0; i < Gate.STRIKES; i++) gate.strike("k1", "10.0.0.2");
        assertEquals(Gate.Verdict.BANNED, gate.check("k1", "10.0.0.9", false));
        assertEquals(Gate.Verdict.BANNED, gate.check("k9", "10.0.0.2", false));
        assertEquals(Gate.BAN_MS, gate.banMs("k1", null));
        now += Gate.BAN_MS;
        assertEquals(Gate.Verdict.PROMPT, gate.check("k1", "10.0.0.2", false));
    }

    @Test
    public void pairedIsKeptAndAtMostTen() {
        for (int i = 0; i < Gate.MAX_PAIRED + 2; i++) {
            now += 1000;
            gate.pair("fp" + i, "id" + i, "PC " + i);
        }
        assertEquals(Gate.MAX_PAIRED, gate.paired().size());
        assertFalse("the least recently used went", gate.isPaired("fp0"));
        assertFalse(gate.isPaired("fp1"));
        assertEquals("PC 11", gate.paired().get(0).name);
        gate.seen("fp5", "Renamed", "192.168.1.20");
        Gate again = new Gate(() -> now, store);
        assertTrue(again.isPaired("fp11"));
        assertEquals("Renamed", again.get("fp5").name);
        assertEquals("192.168.1.20", again.get("fp5").host);
        assertEquals(Gate.Verdict.PAIRED, again.check("fp5", "192.168.1.20", false));
        assertEquals("pair:true pairs again", Gate.Verdict.PROMPT, again.check("fp5", "192.168.1.20", true));
        again.forget("fp5");
        assertNull(again.get("fp5"));
    }

    @Test
    public void aReinstalledComputerReplacesItsOldKey() {
        gate.pair("old", "pc", "PC");
        gate.pair("new", "pc", "PC");
        assertFalse(gate.isPaired("old"));
        assertTrue(gate.isPaired("new"));
    }

    @Test
    public void anIpv6PeerIsItsSlash64() throws Exception {
        assertEquals("2001:db8:1:2::/64", Gate.peerKey(InetAddress.getByName("2001:db8:1:2::20")));
        assertEquals(Gate.peerKey(InetAddress.getByName("2001:db8:1:2::20")),
                Gate.peerKey(InetAddress.getByName("2001:db8:1:2:aaaa::1")));
        assertEquals("192.168.1.20", Gate.peerKey(InetAddress.getByName("192.168.1.20")));
        assertEquals("192.168.1.20", Gate.peerKey(InetAddress.getByAddress(new byte[]{0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                (byte) 0xff, (byte) 0xff, (byte) 192, (byte) 168, 1, 20})));
    }
}
