package com.ahuva.ipfinder.core;

import java.io.ByteArrayOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/**
 * Minimal SNMPv1 GET (UDP 161) with a small BER codec. Reads sysDescr/sysName for device identification and,
 * because an SNMPv1 agent only answers when the community string matches, doubles as a default-community check.
 */
public final class Snmp {
    public static final int PORT = 161;
    private static final Charset L1 = Charset.forName("ISO-8859-1");

    // sysDescr.0 = 1.3.6.1.2.1.1.1.0 ; sysName.0 = ...1.5.0
    private static final byte[] OID_SYSDESCR = {0x2B, 6, 1, 2, 1, 1, 1, 0};
    private static final byte[] OID_SYSNAME = {0x2B, 6, 1, 2, 1, 1, 5, 0};

    private Snmp() {}

    /** Community strings worth trying on gear that should never use them. */
    public static final String[] DEFAULT_COMMUNITIES = {"public", "private", "community", "manager", "admin", "cisco"};

    public static final class Result {
        public String sysDescr;
        public String sysName;
        public String community;   // the community that answered (evidence of a default string)
        public boolean responded;
    }

    /** Tries the given communities in order; stops at the first that answers. */
    public static Result audit(String ip, String[] communities, int timeoutMs) {
        Result r = new Result();
        DatagramSocket sock = null;
        try {
            sock = new DatagramSocket();
            sock.setSoTimeout(timeoutMs);
            InetAddress addr = InetAddress.getByName(ip);
            for (String community : communities) {
                String descr = get(sock, addr, community, OID_SYSDESCR, timeoutMs);
                if (descr == null) continue;
                r.responded = true;
                r.community = community;
                r.sysDescr = descr;
                r.sysName = get(sock, addr, community, OID_SYSNAME, timeoutMs);
                return r;
            }
        } catch (Exception ignored) {
        } finally {
            if (sock != null) sock.close();
        }
        return r;
    }

    private static String get(DatagramSocket sock, InetAddress addr, String community, byte[] oid, int timeoutMs) {
        try {
            byte[] req = buildGet(community, oid, (int) (System.nanoTime() & 0x7FFFFFFF));
            sock.send(new DatagramPacket(req, req.length, addr, PORT));
            byte[] rx = new byte[2048];
            DatagramPacket in = new DatagramPacket(rx, rx.length);
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                try {
                    sock.receive(in);
                } catch (SocketTimeoutException e) {
                    return null;
                }
                String v = parseResponseValue(in.getData(), in.getLength());
                if (v != null) return v;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    public static Finding toFinding(Result r) {
        if (!r.responded || r.community == null) return null;
        boolean writable = "private".equalsIgnoreCase(r.community);
        return new Finding(writable ? Severity.HIGH : Severity.HIGH, "Default credentials",
                "SNMP answers to the default community \"" + r.community + "\"",
                "The device replied to SNMP with a well-known community string" + (r.sysDescr != null ? " (" + trim(r.sysDescr, 80) + ")" : "")
                        + ". Anyone on the network can read its configuration" + (writable ? ", and \"private\" often allows writes." : "."),
                "Change the SNMP community to a strong, unique value (or disable SNMP/upgrade to SNMPv3 with auth+privacy), and restrict UDP 161 to your management hosts.",
                PORT);
    }

    private static String trim(String s, int n) {
        return s.length() > n ? s.substring(0, n) + "…" : s;
    }

    // ------------------------------------------------------------------ BER

    static byte[] buildGet(String community, byte[] oidContent, int requestId) {
        byte[] version = tlv(0x02, new byte[]{0x00});
        byte[] comm = tlv(0x04, community.getBytes(L1));
        byte[] oid = tlv(0x06, oidContent);
        byte[] nul = tlv(0x05, new byte[0]);
        byte[] varbind = tlv(0x30, concat(oid, nul));
        byte[] varbindList = tlv(0x30, varbind);
        byte[] reqId = tlv(0x02, intBytes(requestId));
        byte[] zero1 = tlv(0x02, new byte[]{0x00});
        byte[] zero2 = tlv(0x02, new byte[]{0x00});
        byte[] pdu = tlv(0xA0, concat(concat(reqId, zero1), concat(zero2, varbindList)));
        return tlv(0x30, concat(concat(version, comm), pdu));
    }

    /** Walks the GetResponse and returns the first varbind value as text, or null on error/no-such-object. */
    static String parseResponseValue(byte[] b, int len) {
        try {
            int[] msg = readTlv(b, 0, len);
            if (msg == null || msg[0] != 0x30) return null;
            int p = msg[1], end = msg[1] + msg[2];
            int[] version = readTlv(b, p, end); if (version == null) return null; p = version[1] + version[2];
            int[] comm = readTlv(b, p, end); if (comm == null) return null; p = comm[1] + comm[2];
            int[] pdu = readTlv(b, p, end); if (pdu == null || pdu[0] != 0xA2) return null;
            int pp = pdu[1], pend = pdu[1] + pdu[2];
            int[] reqId = readTlv(b, pp, pend); if (reqId == null) return null; pp = reqId[1] + reqId[2];
            int[] errStatus = readTlv(b, pp, pend); if (errStatus == null) return null;
            if (readIntValue(b, errStatus) != 0) return null; // noSuchName etc.
            pp = errStatus[1] + errStatus[2];
            int[] errIndex = readTlv(b, pp, pend); if (errIndex == null) return null; pp = errIndex[1] + errIndex[2];
            int[] vbl = readTlv(b, pp, pend); if (vbl == null || vbl[0] != 0x30) return null;
            int[] vb = readTlv(b, vbl[1], vbl[1] + vbl[2]); if (vb == null || vb[0] != 0x30) return null;
            int vp = vb[1], vend = vb[1] + vb[2];
            int[] oid = readTlv(b, vp, vend); if (oid == null) return null; vp = oid[1] + oid[2];
            int[] val = readTlv(b, vp, vend); if (val == null) return null;
            return valueToString(b, val);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String valueToString(byte[] b, int[] tlv) {
        int tag = tlv[0], start = tlv[1], vlen = tlv[2];
        switch (tag) {
            case 0x04: { // OCTET STRING
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < vlen; i++) {
                    int c = b[start + i] & 0xFF;
                    sb.append(c == '\n' ? ' ' : c == '\r' ? ' ' : (c >= 0x20 && c < 0x7F) ? (char) c : (c >= 0x80 ? (char) c : '.'));
                }
                String s = sb.toString().trim();
                return s.isEmpty() ? "" : s;
            }
            case 0x05: // NULL
                return null;
            case 0x02: case 0x41: case 0x42: case 0x43: case 0x44: // INTEGER/Counter/Gauge/TimeTicks
                return String.valueOf(readIntValue(b, tlv));
            case 0x06: { // OID
                StringBuilder sb = new StringBuilder();
                int first = b[start] & 0xFF;
                sb.append(first / 40).append('.').append(first % 40);
                long v = 0;
                for (int i = 1; i < vlen; i++) {
                    int c = b[start + i] & 0xFF;
                    v = (v << 7) | (c & 0x7F);
                    if ((c & 0x80) == 0) { sb.append('.').append(v); v = 0; }
                }
                return sb.toString();
            }
            default:
                return "";
        }
    }

    // returns {tag, valueStart, valueLen} or null; bounds-checked within [pos,end)
    static int[] readTlv(byte[] b, int pos, int end) {
        if (pos + 2 > end) return null;
        int tag = b[pos] & 0xFF;
        int lenByte = b[pos + 1] & 0xFF;
        int valStart, valLen;
        if ((lenByte & 0x80) == 0) {
            valLen = lenByte;
            valStart = pos + 2;
        } else {
            int n = lenByte & 0x7F;
            if (n == 0 || n > 4 || pos + 2 + n > end) return null;
            int l = 0;
            for (int i = 0; i < n; i++) l = (l << 8) | (b[pos + 2 + i] & 0xFF);
            valLen = l;
            valStart = pos + 2 + n;
        }
        if (valLen < 0 || valStart + valLen > end) return null;
        return new int[]{tag, valStart, valLen};
    }

    private static long readIntValue(byte[] b, int[] tlv) {
        long v = 0;
        for (int i = 0; i < tlv[2]; i++) v = (v << 8) | (b[tlv[1] + i] & 0xFF);
        return v;
    }

    static byte[] intBytes(int v) {
        List<Byte> bytes = new ArrayList<>();
        if (v == 0) return new byte[]{0};
        long x = v & 0xFFFFFFFFL;
        List<Byte> tmp = new ArrayList<>();
        while (x > 0) { tmp.add((byte) (x & 0xFF)); x >>= 8; }
        // big-endian
        for (int i = tmp.size() - 1; i >= 0; i--) bytes.add(tmp.get(i));
        // leading 0 if the top bit is set (keep it positive)
        if ((bytes.get(0) & 0x80) != 0) bytes.add(0, (byte) 0);
        byte[] out = new byte[bytes.size()];
        for (int i = 0; i < out.length; i++) out[i] = bytes.get(i);
        return out;
    }

    static byte[] encodeLength(int n) {
        if (n < 0x80) return new byte[]{(byte) n};
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] tmp = new byte[4];
        int i = 0;
        int x = n;
        while (x > 0) { tmp[i++] = (byte) (x & 0xFF); x >>= 8; }
        o.write(0x80 | i);
        for (int j = i - 1; j >= 0; j--) o.write(tmp[j]);
        return o.toByteArray();
    }

    static byte[] tlv(int tag, byte[] content) {
        byte[] len = encodeLength(content.length);
        byte[] out = new byte[1 + len.length + content.length];
        out[0] = (byte) tag;
        System.arraycopy(len, 0, out, 1, len.length);
        System.arraycopy(content, 0, out, 1 + len.length, content.length);
        return out;
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }
}
