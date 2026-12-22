package com.phoneai.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ConnectorTunnelTest {
    @Test public void findsQuickTunnelUrl() {
        assertEquals("https://don-upgrades-jumping-leaders.trycloudflare.com",
                ConnectorTunnel.findUrl("2026-12-13T10:45:01Z INF |  https://don-upgrades-jumping-leaders.trycloudflare.com                    |"));
    }

    @Test public void skipsApiHostAndOtherLines() {
        assertNull(ConnectorTunnel.findUrl("INF Requesting new quick Tunnel on trycloudflare.com..."));
        assertNull(ConnectorTunnel.findUrl("ERR failed to request quick Tunnel: Post \"https://api.trycloudflare.com/tunnel\": 429"));
        assertNull(ConnectorTunnel.findUrl("INF Visit it at https://www.cloudflare.com/website-terms/"));
        assertNull(ConnectorTunnel.findUrl(null));
    }

    @Test public void findsNgrokUrl() {
        assertEquals("https://calm-otter-12.ngrok-free.app",
                ConnectorTunnel.findNgrokUrl("t=2026-12-14T10:30:01+0800 lvl=info msg=\"started tunnel\" obj=tunnels name=command_line addr=http://127.0.0.1:47323 url=https://calm-otter-12.ngrok-free.app"));
        assertNull(ConnectorTunnel.findNgrokUrl("t=2026-12-14T10:30:00+0800 lvl=info msg=\"client session established\" obj=tunnels.session"));
        assertNull(ConnectorTunnel.findNgrokUrl(null));
    }

    @Test public void whyKeepsNgrokError() {
        assertEquals("authentication failed: The authtoken you specified does not look like a proper ngrok authtoken.",
                ConnectorTunnel.why("t=2026-12-14T10:30:00+0800 lvl=eror msg=\"failed to reconnect session\" obj=tunnels.session err=\"authentication failed: The authtoken you specified does not look like a proper ngrok authtoken.\""));
    }

    @Test public void whyOfJoinsNgrokErrorBanner() {
        java.util.List<String> l = java.util.Arrays.asList(
                "ERROR:  authentication failed: Your authtoken is invalid.",
                "ERROR:",
                "ERROR:  ERR_NGROK_107",
                "ERROR:");
        assertEquals("authentication failed: Your authtoken is invalid. ERR_NGROK_107", ConnectorTunnel.whyOf(l));
    }

    @Test public void hexIsLowercase() {
        assertEquals("00ff10", ConnectorTunnel.hex(new byte[]{0, (byte) 0xff, 0x10}));
    }

    @Test public void pinnedVersionMatchesUrl() {
        assertEquals("https://github.com/cloudflare/cloudflared/releases/download/2026.12.0/cloudflared-linux-arm64", ConnectorTunnel.DOWNLOAD);
        assertEquals(64, ConnectorTunnel.SHA256.length());
    }

    @Test public void whyStripsTimeAndLevel() {
        assertEquals("failed to request quick Tunnel: dial tcp: lookup api.trycloudflare.com on [::1]:53: connection refused",
                ConnectorTunnel.why("failed to request quick Tunnel: dial tcp: lookup api.trycloudflare.com on [::1]:53: connection refused"));
        assertEquals("Requesting new quick Tunnel on trycloudflare.com...",
                ConnectorTunnel.why("2026-12-14T00:30:01Z INF Requesting new quick Tunnel on trycloudflare.com..."));
    }

    @Test public void dnsRelayRulesOnlyTouchRootLoopback() {
        String r = DnsRelay.rules("-I");
        assertTrue(r.contains("-d 127.0.0.1 --dport 53 -m owner --uid-owner 0"));
        assertTrue(r.contains("-d ::1 --dport 53 -m owner --uid-owner 0"));
        assertTrue(r.contains("--to-ports " + DnsRelay.PORT));
    }
}
