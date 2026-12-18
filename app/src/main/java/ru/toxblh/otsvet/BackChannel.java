// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import android.content.Context;

import org.json.JSONObject;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;

/**
 * The back channel (PROTOCOL.md 4): the phone tells a paired computer with no connection to it that its calls
 * setting changed. TLS to the computer's {@code _otsvet-pc._tcp} port, both certificates: this phone's own, and the
 * computer's checked against the one pinned when it paired. One {@code calls_setup} line, no answer; the computer
 * then connects as usual. Where mDNS does not show the computer, its last address and the default port are tried.
 */
final class BackChannel {
    private BackChannel() {
    }

    /** Where to try, in order: the address mDNS gave for its id, then the one it last came from. */
    static List<InetSocketAddress> targets(Otsvet.Computer seen, String lastHost) {
        List<InetSocketAddress> out = new ArrayList<>();
        if (seen != null && seen.host != null && seen.port > 0) {
            out.add(InetSocketAddress.createUnresolved(seen.host, seen.port));
        }
        if (lastHost != null && !lastHost.isEmpty()) {
            boolean same = !out.isEmpty() && lastHost.equals(seen.host) && seen.port == Otsvet.COMPUTER_PORT;
            if (!same) out.add(InetSocketAddress.createUnresolved(lastHost, Otsvet.COMPUTER_PORT));
        }
        return out;
    }

    /** Tells the computer paired under {@code fp} that its setting is {@code mode} now; on a thread of its own. */
    static void tell(Context context, String fp, String mode) {
        Context c = context.getApplicationContext();
        Gate.Computer pc = ControlServer.gate(c).get(fp);
        if (pc == null) return;
        byte[] pin = Pairing.unhex(fp);
        Thread t = new Thread(() -> {
            try {
                Identity me = Identity.load(c, Identity.ALIAS);
                JSONObject line = CallsWire.setupTold(Otsvet.id(c), Otsvet.name(c), mode);
                for (InetSocketAddress at : targets(Otsvet.nearby(pc.id), pc.host)) {
                    if (send(at, Identity.keyManager(me.key, me.cert), pin, line)) {
                        Log.i("calls: the computer was told on its back channel");
                        return;
                    }
                }
                Log.i("calls: the computer's back channel was not reached");
            } catch (IOException | GeneralSecurityException | RuntimeException e) {
                Log.w("calls: telling the computer failed: " + CallRedact.failure(e));
            }
        }, "otsvet-back");
        t.setDaemon(true);
        t.start();
    }

    /** The line to {@code at}: true when it went to the computer whose certificate is {@code pin}. Never throws. */
    static boolean send(InetSocketAddress at, KeyManager keys, byte[] pin, JSONObject line) {
        try (Socket raw = new Socket()) {
            InetAddress host = InetAddress.getByName(at.getHostString());   // a literal: no lookup
            raw.connect(new InetSocketAddress(host, at.getPort()), 4000);
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(new KeyManager[]{keys}, new TrustManager[]{new Identity.AnyCertificate()}, null);
            try (SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket(raw, at.getHostString(), at.getPort(),
                    true)) {
                s.setSoTimeout(8000);
                s.setEnabledProtocols(ControlServer.tls12and13(s.getSupportedProtocols()));
                s.startHandshake();
                Certificate[] chain = s.getSession().getPeerCertificates();
                byte[] seen = chain.length > 0 && chain[0] instanceof X509Certificate
                        ? Identity.fingerprint((X509Certificate) chain[0]) : null;
                // Only the computer this phone paired with hears of its setting.
                if (seen == null || pin == null || !MessageDigest.isEqual(pin, seen)) return false;
                OutputStream out = s.getOutputStream();
                out.write((line.toString() + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
                // The computer closes once it has read the line: wait for that, briefly, so it is not cut off.
                try {
                    s.getInputStream().read();
                } catch (IOException closed) {
                    // closed is as good as read
                }
                return true;
            }
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            return false;
        }
    }
}
