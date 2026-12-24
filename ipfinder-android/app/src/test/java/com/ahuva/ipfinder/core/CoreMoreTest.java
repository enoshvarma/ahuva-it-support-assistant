package com.ahuva.ipfinder.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

/** Complements CoreTest: pure-logic coverage for IP math, ports, export, classification and the banner path. */
public class CoreMoreTest {

    @Test public void ipMathIsSignSafe() {
        assertEquals(0xFFFFFFFFL, IpUtils.toLong("255.255.255.255"));
        assertEquals("255.255.255.255", IpUtils.toIp(0xFFFFFFFFL));
        assertEquals("200.100.50.25", IpUtils.toIp(IpUtils.toLong("200.100.50.25")));
        assertEquals("240.0.0.1", IpUtils.toIp(IpUtils.toLong("240.0.0.1")));
        // byte[] round trip for a high address (top bit set)
        assertEquals(0xC0A80101L, IpUtils.toLong(IpUtils.toBytes(IpUtils.toLong("192.168.1.1"))));
    }

    @Test public void privateRanges() {
        assertTrue(IpUtils.isPrivate(IpUtils.toLong("10.255.255.255")));
        assertTrue(IpUtils.isPrivate(IpUtils.toLong("172.16.0.1")));
        assertTrue(IpUtils.isPrivate(IpUtils.toLong("172.31.255.255")));
        assertFalse(IpUtils.isPrivate(IpUtils.toLong("172.32.0.1")));
        assertTrue(IpUtils.isPrivate(IpUtils.toLong("192.168.0.1")));
        assertTrue(IpUtils.isPrivate(IpUtils.toLong("100.64.0.1")));   // CGNAT
        assertTrue(IpUtils.isPrivate(IpUtils.toLong("169.254.1.1")));  // link-local
        assertFalse(IpUtils.isPrivate(IpUtils.toLong("8.8.8.8")));
        assertFalse(IpUtils.isPrivate(IpUtils.toLong("1.1.1.1")));
    }

    @Test public void macBytesAndRandomized() {
        byte[] b = IpUtils.macBytes("AA:BB:CC:00:11:22");
        assertEquals(6, b.length);
        assertEquals((byte) 0xAA, b[0]);
        assertEquals((byte) 0x22, b[5]);
        assertTrue(IpUtils.isRandomizedMac("AA:BB:CC:00:11:22"));   // 0xAA -> locally administered bit set
        assertFalse(IpUtils.isRandomizedMac("B8:27:EB:11:22:33"));  // Raspberry Pi, globally unique
        try { IpUtils.macBytes("not-a-mac"); fail("expected reject"); } catch (IllegalArgumentException ok) { }
    }

    @Test public void parseTargetsDedupAndLimits() {
        assertEquals(1, IpUtils.parseTargets("10.0.0.1, 10.0.0.1-10.0.0.1").size());
        assertEquals(5, IpUtils.parseTargets("10.0.0.1-5").size());
        // prefix larger than /16 is refused to avoid runaway ranges
        try { IpUtils.parseTargets("1.2.3.4/15"); fail("expected reject /15"); } catch (IllegalArgumentException ok) { }
        // /24 across two different nets de-dups the overlap
        assertEquals(254, IpUtils.parseTargets("192.168.1.0/24, 192.168.1.10").size());
    }

    @Test public void portsHelpers() {
        assertTrue(Ports.isHttp(8080));
        assertTrue(Ports.isHttp(80));
        assertFalse(Ports.isHttp(443));
        assertTrue(Ports.isHttps(443));
        assertTrue(Ports.isHttps(8443));
        assertFalse(Ports.isHttps(80));
        assertEquals("SSH", Ports.name(22).contains("SSH") ? "SSH" : Ports.name(22));
        assertEquals("Unknown", Ports.name(12345));
        assertEquals(Arrays.asList(80, 443, 8000, 8001, 8002), Ports.toList(Ports.parse("80,80,443,8000-8002")));
        assertEquals(Arrays.asList(440, 441, 442, 443), Ports.toList(Ports.parse("443-440"))); // reversed range
    }

    @Test public void exporterVendorPrecedence() {
        Device d = new Device("10.0.0.1");
        d.vendor = "Private (randomized MAC)";
        d.manufacturer = "Apple, Inc.";
        assertEquals("Apple, Inc.", Exporter.vendorOf(d)); // real brand beats a Private OUI
        d.vendor = "Intel Corporate";
        d.manufacturer = null;
        assertEquals("Intel Corporate", Exporter.vendorOf(d));
        d.vendor = null;
        d.manufacturer = "Samsung";
        assertEquals("Samsung", Exporter.vendorOf(d));
        d.vendor = "Intel Corporate";
        d.manufacturer = "Samsung";
        assertEquals("Intel Corporate", Exporter.vendorOf(d)); // non-Private vendor wins
    }

    @Test public void exporterEscapesAndInjection() {
        Device d = new Device("10.0.0.7");
        d.alive = true;
        d.customName = "@cmd+evil";            // spreadsheet formula injection
        d.openPorts.add(80);
        d.mac = "AA:BB:CC:DD:EE:FF";
        Classifier.classify(d);
        String csv = Exporter.export(Collections.singletonList(d), Exporter.CSV, "r");
        assertTrue(csv.contains("'@cmd+evil"));          // neutralized with a leading quote

        Device h = new Device("10.0.0.8");
        h.alive = true;
        h.customName = "Rogue <b>&\"AP\"";
        String html = Exporter.export(Collections.singletonList(h), Exporter.HTML, "x");
        assertTrue(html.contains("Rogue &lt;b&gt;&amp;&quot;AP&quot;"));
        assertFalse(html.contains("<b>&\"AP")); // raw markup must not leak through

        String json = Exporter.export(Collections.singletonList(d), Exporter.JSON, "r");
        assertTrue(json.contains("\"mac\": \"AA:BB:CC:DD:EE:FF\""));
        assertTrue(json.contains("\"ports\""));
        assertTrue(json.contains("\"name\""));
    }

    @Test public void classifierCommonTypes() {
        assertEquals(DeviceType.CAMERA, typeOf(dev(554)));
        assertEquals(DeviceType.PHONE_ANDROID, typeOf(dev(5555)));
        assertEquals(DeviceType.PHONE_IOS, typeOf(dev(62078)));
        assertEquals(DeviceType.LINUX, typeOf(dev(22)));
        assertEquals(DeviceType.NETWORK, typeOf(dev(8291)));       // MikroTik Winbox, no DNS -> switch/AP

        Device gw = dev(53, 80);
        gw.isGateway = true;
        assertEquals(DeviceType.ROUTER, typeOf(gw));

        Device self = new Device("10.0.0.2");
        self.alive = true;
        self.isSelf = true;
        Classifier.classify(self);
        assertEquals(DeviceType.SELF, self.type);

        Device nas = new Device("10.0.0.3");
        nas.alive = true;
        nas.vendor = "Synology";
        nas.openPorts.add(5000);
        Classifier.classify(nas);
        assertEquals(DeviceType.NAS, nas.type);

        Device linux = dev(22);
        linux.sshBanner = "SSH-2.0-OpenSSH_9.6p1 Ubuntu-3ubuntu13";
        Classifier.classify(linux);
        assertEquals(DeviceType.LINUX, linux.type);
        assertEquals("Ubuntu Linux", linux.os);
    }

    @Test public void deviceKeyAndDisplayName() {
        Device real = new Device("10.0.0.10");
        real.mac = "B8:27:EB:11:22:33";
        assertEquals("mac:B8:27:EB:11:22:33", real.key()); // stable across IP changes

        Device rnd = new Device("10.0.0.11");
        rnd.mac = "AA:BB:CC:DD:EE:FF"; // locally administered -> unstable, key by IP
        assertEquals("ip:10.0.0.11", rnd.key());

        Device none = new Device("10.0.0.12");
        assertEquals("ip:10.0.0.12", none.key());

        Device d = new Device("10.0.0.13");
        d.friendlyName = "Living Room TV";
        d.netbiosName = "LIVINGTV";
        assertEquals("Living Room TV", d.displayName());
        d.customName = "Lobby display";
        assertEquals("Lobby display", d.displayName()); // custom name wins
    }

    @Test public void bannerGrabOverLoopback() throws Exception {
        final java.net.ServerSocket ss = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    java.net.Socket c = ss.accept();
                    c.getOutputStream().write("SSH-2.0-OpenSSH_9.6p1 Debian\r\nextra".getBytes("US-ASCII"));
                    c.getOutputStream().flush();
                    Thread.sleep(50);
                    c.close();
                } catch (Exception ignored) { }
            }
        });
        t.setDaemon(true);
        t.start();
        try {
            String banner = TcpProbe.grabBanner("127.0.0.1", ss.getLocalPort(), 2000);
            assertEquals("SSH-2.0-OpenSSH_9.6p1 Debian", banner); // first line only
        } finally {
            ss.close();
        }
    }

    private static Device dev(int... ports) {
        Device d = new Device("10.0.0.50");
        d.alive = true;
        for (int p : ports) d.openPorts.add(p);
        return d;
    }

    private static String typeOf(Device d) {
        Classifier.classify(d);
        return d.type;
    }
}
