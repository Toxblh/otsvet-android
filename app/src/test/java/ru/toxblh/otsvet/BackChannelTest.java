// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Collections;

/** The back channel's line and where it goes (PROTOCOL.md 4): mDNS first, then the last address on 47822. */
public class BackChannelTest {
    @Test
    public void theLineIsTheExample() throws Exception {
        assertTrue(CallsFakes.same(CallsFakes.example("calls_setup", "ask-port"),
                CallsWire.setupTold("3f6c2b1e-8a4d-4c7b-9e21-5d0a7c9b1e42", "Pixel 8", "voice")));
        assertEquals(Collections.emptyList(), ProtocolSchema.errors("calls_setup",
                CallsWire.setupTold("x", "Pixel 8", "off").toString()));
    }

    @Test
    public void mdnsFirstThenTheLastAddress() {
        Otsvet.Computer seen = new Otsvet.Computer("pc", "PC", "192.168.1.20", 50000);
        assertEquals("[192.168.1.20:50000, 192.168.1.30:47822]",
                BackChannel.targets(seen, "192.168.1.30").toString().replace("/<unresolved>", ""));
        assertEquals("[192.168.1.30:47822]", BackChannel.targets(null, "192.168.1.30").toString()
                .replace("/<unresolved>", ""));
        Otsvet.Computer usual = new Otsvet.Computer("pc", "PC", "192.168.1.30", Otsvet.COMPUTER_PORT);
        assertEquals("the same twice is tried once", 1, BackChannel.targets(usual, "192.168.1.30").size());
        assertEquals(0, BackChannel.targets(null, null).size());
    }
}
