// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The voice datagrams of PROTOCOL.md 6: a 24-byte big-endian header, then one sound frame sealed with AES-128-GCM
 * (nonce {@code kind | 0 0 0 | sequence | 0 0 0 0}, associated data the header with the parity bit and the shard
 * index cleared), and with flag bit5 a count and earlier datagrams as copies. Plain Java: it runs in the shell's
 * process (VoiceEngine) and in the JVM tests.
 */
final class VoiceWire {
    static final int HEADER = 24;
    static final int TAG = 16;
    static final int KIND_AUDIO = 2;
    static final int F_CONFIG = 2;
    static final int F_PARITY = 4;
    static final int F_RED = 0x20;
    /** How far back a copy may be (otsvet-proto red.rs). */
    static final int MAX_BACK = 8;

    private VoiceWire() {
    }

    static final class Header {
        int kind;
        int flags;
        int index;
        int dataShards;
        int parityShards;
        long seq;
        long ptsUs;
        int len;
        int host;

        byte[] bytes() {
            ByteBuffer b = ByteBuffer.allocate(HEADER);
            b.put((byte) kind).put((byte) flags).putShort((short) index).putShort((short) dataShards)
                    .putShort((short) parityShards).putInt((int) seq).putInt((int) ptsUs).putInt(len)
                    .putShort((short) host).putShort((short) 0);
            return b.array();
        }

        static Header parse(byte[] d, int off, int n) {
            if (n < HEADER) return null;
            ByteBuffer b = ByteBuffer.wrap(d, off, HEADER);
            Header h = new Header();
            h.kind = b.get() & 0xff;
            h.flags = b.get() & 0xff;
            h.index = b.getShort() & 0xffff;
            h.dataShards = b.getShort() & 0xffff;
            h.parityShards = b.getShort() & 0xffff;
            h.seq = b.getInt() & 0xffffffffL;
            h.ptsUs = b.getInt() & 0xffffffffL;
            h.len = b.getInt();
            h.host = b.getShort() & 0xffff;
            return h;
        }
    }

    private static byte[] nonce(byte[] header) {
        byte[] n = new byte[12];
        n[0] = header[0];
        System.arraycopy(header, 8, n, 4, 4);
        return n;
    }

    private static byte[] aad(byte[] header) {
        byte[] a = header.clone();
        a[1] &= (byte) ~F_PARITY;
        a[2] = 0;
        a[3] = 0;
        return a;
    }

    /** One direction's key: seals what this end sends, or opens what the other end sent. */
    static final class Seal {
        private final SecretKeySpec key;
        private final Cipher cipher;

        Seal(byte[] key) throws GeneralSecurityException {
            if (key.length != 16) throw new GeneralSecurityException("an AES-128 key is 16 bytes");
            this.key = new SecretKeySpec(key, "AES");
            this.cipher = Cipher.getInstance("AES/GCM/NoPadding");
        }

        byte[] seal(byte[] header, byte[] frame, int off, int n) throws GeneralSecurityException {
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce(header)));
            cipher.updateAAD(aad(header));
            return cipher.doFinal(frame, off, n);
        }

        /** The plain frame, or null when it does not authenticate (a lost frame). */
        byte[] open(byte[] header, byte[] sealed, int off, int n) {
            try {
                cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, nonce(header)));
                cipher.updateAAD(aad(header));
                return cipher.doFinal(sealed, off, n);
            } catch (GeneralSecurityException | IllegalStateException e) {
                return null;
            }
        }
    }

    /** The sending end of one stream: each frame under its own sequence number, from 0; no copies are added. */
    static final class Giver {
        private final Seal seal;
        private long seq;

        Giver(byte[] key) throws GeneralSecurityException {
            seal = new Seal(key);
        }

        byte[] packet(long ptsUs, byte[] frame, int n) throws GeneralSecurityException {
            Header h = new Header();
            h.kind = KIND_AUDIO;
            h.dataShards = 1;
            h.seq = seq;
            h.ptsUs = ptsUs & 0xffffffffL;
            h.len = n + TAG;
            seq = (seq + 1) & 0xffffffffL;
            byte[] hb = h.bytes();
            byte[] sealed = seal.seal(hb, frame, 0, n);
            byte[] out = new byte[HEADER + sealed.length];
            System.arraycopy(hb, 0, out, 0, HEADER);
            System.arraycopy(sealed, 0, out, HEADER, sealed.length);
            return out;
        }
    }

    /** The receiving end of one stream: frames once each and in order, copies taking the place of lost ones. */
    static final class Taker {
        private final Seal seal;
        private long last = -1;

        Taker(byte[] key) throws GeneralSecurityException {
            seal = new Seal(key);
        }

        private boolean newer(long seq) {
            return last < 0 || (seq != last && ((seq - last) & 0xffffffffL) < 0x7fffffffL);
        }

        private byte[] open(Header h, byte[] d, int off) {
            byte[] hb = new byte[HEADER];
            System.arraycopy(d, off, hb, 0, HEADER);
            return seal.open(hb, d, off + HEADER, h.len);
        }

        /** The frames datagram {@code d} brings, oldest first. */
        List<byte[]> take(byte[] d, int n) {
            List<byte[]> out = new ArrayList<>();
            Header h = Header.parse(d, 0, n);
            if (h == null || h.kind != KIND_AUDIO || h.dataShards != 1 || h.index != 0
                    || (h.flags & F_CONFIG) != 0 || h.len < TAG || HEADER + h.len > n) {
                return out;
            }
            if ((h.flags & F_RED) != 0) {
                List<Header> hs = new ArrayList<>();
                List<Integer> at = new ArrayList<>();
                int p = HEADER + h.len;
                if (p < n) {
                    int count = d[p] & 0xff;
                    p++;
                    for (int i = 0; i < count && p + HEADER <= n; i++) {
                        Header c = Header.parse(d, p, n - p);
                        if (c == null || c.len < TAG || p + HEADER + c.len > n) break;
                        hs.add(c);
                        at.add(p);
                        p += HEADER + c.len;
                    }
                }
                // Oldest first.
                Integer[] order = new Integer[hs.size()];
                for (int i = 0; i < order.length; i++) order[i] = i;
                java.util.Arrays.sort(order, (a, b) -> Long.compare(hs.get(a).seq, hs.get(b).seq));
                for (int i : order) {
                    Header c = hs.get(i);
                    if (c.seq != h.seq && newer(c.seq) && ((h.seq - c.seq) & 0xffffffffL) <= MAX_BACK) {
                        byte[] f = open(c, d, at.get(i));
                        if (f != null) {
                            last = c.seq;
                            out.add(f);
                        }
                    }
                }
            }
            if (newer(h.seq)) {
                byte[] f = open(h, d, 0);
                if (f != null) {
                    last = h.seq;
                    out.add(f);
                }
            }
            return out;
        }
    }
}
