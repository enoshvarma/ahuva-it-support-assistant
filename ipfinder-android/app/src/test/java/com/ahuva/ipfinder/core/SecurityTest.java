package com.ahuva.ipfinder.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

/** Tests for the security suite: findings model, passive rules, SNMP/SMB/TLS codecs and the credential audit. */
public class SecurityTest {

    @Test public void severityOrdering() {
        assertEquals(Severity.CRITICAL, Severity.max(Severity.LOW, Severity.CRITICAL));
        assertEquals(Severity.HIGH, Severity.max(Severity.HIGH, Severity.MEDIUM));
        assertTrue(Severity.CRITICAL.rank > Severity.HIGH.rank);
        assertTrue(Severity.HIGH.rank > Severity.LOW.rank);
    }

    @Test public void findingDedupeSortAndJson() {
        Device d = new Device("10.0.0.5");
        List<Finding> fs = new ArrayList<>();
        fs.add(new Finding(Severity.LOW, "cat", "low thing", "d", "fix", 80));
        fs.add(new Finding(Severity.CRITICAL, "cat", "bad thing", "d", "fix", 23));
        fs.add(new Finding(Severity.CRITICAL, "cat", "bad thing", "d", "fix", 23)); // duplicate key
        d.addFindings(fs);
        assertEquals(2, d.findings.size());                    // duplicate dropped
        assertEquals(Severity.CRITICAL, d.findings.get(0).severity); // worst first
        assertEquals(Severity.CRITICAL, d.worstSeverity());
        assertEquals(1, d.findingCount(Severity.HIGH));        // only the critical is >= HIGH

        Device back = Device.fromJson(d.toJson());
        assertEquals(2, back.findings.size());
        assertEquals("bad thing", back.findings.get(0).title);
        assertEquals(23, back.findings.get(0).port);
        assertTrue(back.securityScanned);
    }

    @Test public void passiveRulesFlagRisks() {
        assertTrue(hasFinding(dev(23), Severity.HIGH, "Telnet"));
        assertTrue(hasFinding(dev(6379), Severity.CRITICAL, "Redis"));
        assertTrue(hasFinding(dev(5555), Severity.CRITICAL, "ADB"));
        assertTrue(hasFinding(dev(3389), Severity.MEDIUM, "Remote Desktop"));
        assertTrue(hasFinding(dev(3306), Severity.HIGH, "MySQL"));

        // Plain-HTTP management interface only flagged on management-surface device types.
        Device router = new Device("10.0.0.1");
        router.openPorts.add(80);
        router.type = DeviceType.ROUTER;
        assertTrue(contains(SecurityRules.analyze(router), "plain HTTP"));
        Device pc = new Device("10.0.0.2");
        pc.openPorts.add(80);
        pc.type = DeviceType.WINDOWS;
        assertFalse(contains(SecurityRules.analyze(pc), "plain HTTP"));
    }

    @Test public void riskScoreRanks() {
        List<Device> none = Collections.singletonList(new Device("10.0.0.9"));
        assertEquals(0, SecurityRules.riskScore(none));
        Device crit = dev(6379);
        crit.addFindings(SecurityRules.analyze(crit));
        int score = SecurityRules.riskScore(Collections.singletonList(crit));
        assertTrue("critical should score high, got " + score, score >= 70);
    }

    @Test public void snmpBerRoundTrip() {
        byte[] oid = {0x2B, 6, 1, 2, 1, 1, 1, 0};
        byte[] resp = snmpGetResponse("public", oid, "Test Router v1", 0);
        assertEquals("Test Router v1", Snmp.parseResponseValue(resp, resp.length));
        // error-status != 0 (e.g. noSuchName) -> null
        byte[] err = snmpGetResponse("public", oid, "x", 2);
        assertNull(Snmp.parseResponseValue(err, err.length));
        // A GET request is not a response -> null
        byte[] req = Snmp.buildGet("public", oid, 1);
        assertNull(Snmp.parseResponseValue(req, req.length));
        // length encoding and TLV bounds
        assertEquals(1, Snmp.encodeLength(5).length);
        assertEquals(3, Snmp.encodeLength(300).length); // 0x82 0x01 0x2C
        assertNull(Snmp.readTlv(new byte[]{0x30}, 0, 1)); // truncated
    }

    @Test public void smbParsing() {
        SmbProbe.Result v1 = new SmbProbe.Result();
        SmbProbe.parse(smbV1Response(0x0f), 64, v1); // security mode 0x0f includes signing-required bit 0x08
        assertTrue(v1.smbV1Enabled);
        assertTrue(v1.signingRequired);

        SmbProbe.Result v1b = new SmbProbe.Result();
        SmbProbe.parse(smbV1Response(0x03), 64, v1b); // 0x03 = no signing-required bit
        assertTrue(v1b.smbV1Enabled);
        assertFalse(v1b.signingRequired);

        SmbProbe.Result smb2 = new SmbProbe.Result();
        byte[] b = smbV1Response(0x03);
        b[4] = (byte) 0xFE; // 0xFE 'SMB' = SMB2 => SMBv1 off
        SmbProbe.parse(b, 64, smb2);
        assertFalse(smb2.smbV1Enabled);

        assertTrue(SmbProbe.toFindings(v1).size() >= 1);
        assertEquals(0, SmbProbe.toFindings(smb2).size());
    }

    @Test public void tlsWeakCipher() {
        assertTrue(TlsAudit.isWeakCipher("TLS_RSA_WITH_RC4_128_SHA"));
        assertTrue(TlsAudit.isWeakCipher("SSL_RSA_WITH_3DES_EDE_CBC_SHA"));
        assertTrue(TlsAudit.isWeakCipher("TLS_RSA_WITH_NULL_SHA"));
        assertFalse(TlsAudit.isWeakCipher("TLS_AES_128_GCM_SHA256"));
        assertFalse(TlsAudit.isWeakCipher(null));
    }

    @Test public void base64Vectors() {
        assertEquals("YWRtaW46YWRtaW4=", CredentialAudit.base64("admin:admin".getBytes()));
        assertEquals("YQ==", CredentialAudit.base64("a".getBytes()));
        assertEquals("YWI=", CredentialAudit.base64("ab".getBytes()));
        assertEquals("YWJj", CredentialAudit.base64("abc".getBytes()));
    }

    @Test public void ftpDefaultCredentialDetected() throws Exception {
        ServerSocket ss = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
        int port = ss.getLocalPort();
        Thread server = ftpServer(ss, "admin", "admin");
        server.start();
        try {
            assertTrue(CredentialAudit.ftpHasBanner("127.0.0.1", port, 2000));
            assertTrue(CredentialAudit.ftpTry("127.0.0.1", port, "admin", "admin", 2000));
            assertFalse(CredentialAudit.ftpTry("127.0.0.1", port, "admin", "wrongpw", 2000));
        } finally {
            ss.close();
        }
    }

    @Test public void httpBasicChallengeAndAccept() throws Exception {
        ServerSocket ss = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
        int port = ss.getLocalPort();
        String good = "Basic " + CredentialAudit.base64("admin:admin".getBytes());
        Thread server = httpBasicServer(ss, good);
        server.start();
        try {
            int[] noauth = CredentialAudit.httpStatus("127.0.0.1", port, false, null, 2000);
            assertEquals(401, noauth[0]);
            assertEquals(1, noauth[1]); // Basic challenge advertised
            int[] ok = CredentialAudit.httpStatus("127.0.0.1", port, false, good, 2000);
            assertEquals(200, ok[0]);
            int[] bad = CredentialAudit.httpStatus("127.0.0.1", port, false, "Basic " + CredentialAudit.base64("admin:nope".getBytes()), 2000);
            assertEquals(401, bad[0]);
        } finally {
            ss.close();
        }
    }

    // ------------------------------------------------------------------ helpers

    private static Device dev(int... ports) {
        Device d = new Device("10.0.0.50");
        d.alive = true;
        for (int p : ports) d.openPorts.add(p);
        Classifier.classify(d);
        return d;
    }

    private static boolean hasFinding(Device d, Severity sev, String titleContains) {
        for (Finding f : SecurityRules.analyze(d))
            if (f.severity == sev && f.title.toLowerCase().contains(titleContains.toLowerCase())) return true;
        return false;
    }

    private static boolean contains(List<Finding> fs, String titleContains) {
        for (Finding f : fs) if (f.title.toLowerCase().contains(titleContains.toLowerCase())) return true;
        return false;
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.write(p, 0, p.length);
        return o.toByteArray();
    }

    private static byte[] snmpGetResponse(String community, byte[] oid, String value, int errStatus) {
        byte[] version = Snmp.tlv(0x02, Snmp.intBytes(0));
        byte[] comm = Snmp.tlv(0x04, community.getBytes());
        byte[] oidT = Snmp.tlv(0x06, oid);
        byte[] valT = Snmp.tlv(0x04, value.getBytes());
        byte[] vb = Snmp.tlv(0x30, concat(oidT, valT));
        byte[] vbl = Snmp.tlv(0x30, vb);
        byte[] reqId = Snmp.tlv(0x02, Snmp.intBytes(1));
        byte[] err = Snmp.tlv(0x02, Snmp.intBytes(errStatus));
        byte[] idx = Snmp.tlv(0x02, Snmp.intBytes(0));
        byte[] pdu = Snmp.tlv(0xA2, concat(reqId, err, idx, vbl));
        return Snmp.tlv(0x30, concat(version, comm, pdu));
    }

    private static byte[] smbV1Response(int securityMode) {
        byte[] b = new byte[64];
        b[4] = (byte) 0xFF; b[5] = 'S'; b[6] = 'M'; b[7] = 'B';
        b[8] = 0x72;           // negotiate
        // status 0 at 9..12
        b[36] = 0x11;          // word count 17
        b[37] = 0x00; b[38] = 0x00; // dialect index 0 (accepted)
        b[39] = (byte) securityMode;
        return b;
    }

    private static Thread ftpServer(final ServerSocket ss, final String okUser, final String okPass) {
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                while (!ss.isClosed()) {
                    try {
                        Socket s = ss.accept();
                        handleFtp(s, okUser, okPass);
                    } catch (IOException e) {
                        return;
                    }
                }
            }
        });
        t.setDaemon(true);
        return t;
    }

    private static void handleFtp(Socket s, String okUser, String okPass) {
        try {
            s.setSoTimeout(2000);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            out.write("220 test FTP\r\n".getBytes()); out.flush();
            String user = line(in);
            if (user == null) { s.close(); return; }
            String u = user.replaceFirst("(?i)USER ", "").trim();
            out.write("331 need password\r\n".getBytes()); out.flush();
            String pass = line(in);
            String p = pass == null ? "" : pass.replaceFirst("(?i)PASS ", "").trim();
            out.write((u.equals(okUser) && p.equals(okPass) ? "230 OK\r\n" : "530 denied\r\n").getBytes());
            out.flush();
            s.close();
        } catch (IOException ignored) {
            try { s.close(); } catch (IOException e) { }
        }
    }

    private static Thread httpBasicServer(final ServerSocket ss, final String goodAuth) {
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                while (!ss.isClosed()) {
                    try {
                        Socket s = ss.accept();
                        handleHttp(s, goodAuth);
                    } catch (IOException e) {
                        return;
                    }
                }
            }
        });
        t.setDaemon(true);
        return t;
    }

    private static void handleHttp(Socket s, String goodAuth) {
        try {
            s.setSoTimeout(2000);
            InputStream in = s.getInputStream();
            StringBuilder head = new StringBuilder();
            int c;
            while ((c = in.read()) >= 0) {
                head.append((char) c);
                if (head.length() >= 4 && head.substring(head.length() - 4).equals("\r\n\r\n")) break;
                if (head.length() > 8192) break;
            }
            boolean authed = head.toString().contains("Authorization: " + goodAuth);
            OutputStream out = s.getOutputStream();
            if (authed) out.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nOK".getBytes());
            else out.write("HTTP/1.1 401 Unauthorized\r\nWWW-Authenticate: Basic realm=\"dev\"\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes());
            out.flush();
            s.close();
        } catch (IOException ignored) {
            try { s.close(); } catch (IOException e) { }
        }
    }

    private static String line(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') sb.append((char) c);
        }
        return sb.length() == 0 && c < 0 ? null : sb.toString();
    }
}
