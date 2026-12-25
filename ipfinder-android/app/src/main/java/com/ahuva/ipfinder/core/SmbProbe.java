package com.ahuva.ipfinder.core;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;

/**
 * Detects whether a host still speaks SMBv1 (the EternalBlue/WannaCry protocol) by sending an SMBv1
 * Negotiate Protocol request and checking for a valid SMBv1 response. Also reads the signing policy.
 */
public final class SmbProbe {
    public static final int PORT = 445;

    private SmbProbe() {}

    public static final class Result {
        public boolean reachable;
        public boolean smbV1Enabled;
        public boolean signingRequired;
        public boolean signingReadable;
    }

    // NBSS 4-byte header (len=47) + SMBv1 Negotiate requesting only the "NT LM 0.12" dialect.
    private static byte[] negotiateRequest() {
        byte[] dialect = "\u0002NT LM 0.12\u0000".getBytes(java.nio.charset.Charset.forName("ISO-8859-1"));
        byte[] msg = new byte[32 + 1 + 2 + dialect.length];
        int i = 0;
        msg[i++] = (byte) 0xFF; msg[i++] = 'S'; msg[i++] = 'M'; msg[i++] = 'B'; // protocol
        msg[i++] = 0x72;                                                         // Negotiate
        i += 4;                                                                   // NT status 0
        msg[i++] = 0x18;                                                          // flags
        msg[i++] = 0x53; msg[i++] = (byte) 0xC8;                                  // flags2
        i += 2;                                                                    // PIDHigh
        i += 8;                                                                    // signature
        i += 2;                                                                    // reserved
        i += 2;                                                                    // TID
        msg[i++] = 0x2F; msg[i++] = 0x4B;                                          // PID
        i += 2;                                                                    // UID
        msg[i++] = (byte) 0xC5; msg[i++] = 0x5E;                                   // MID
        msg[i++] = 0x00;                                                           // WordCount
        msg[i++] = (byte) (dialect.length & 0xFF); msg[i++] = (byte) (dialect.length >> 8); // ByteCount
        System.arraycopy(dialect, 0, msg, i, dialect.length);
        byte[] out = new byte[4 + msg.length];
        out[0] = 0x00; out[1] = 0x00;
        out[2] = (byte) (msg.length >> 8); out[3] = (byte) (msg.length & 0xFF);
        System.arraycopy(msg, 0, out, 4, msg.length);
        return out;
    }

    public static Result audit(String ip, int timeoutMs) {
        Result r = new Result();
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(ip, PORT), timeoutMs);
            r.reachable = true;
            s.setSoTimeout(timeoutMs);
            OutputStream out = s.getOutputStream();
            out.write(negotiateRequest());
            out.flush();
            InputStream in = s.getInputStream();
            byte[] buf = new byte[512];
            int n = readAtLeast(in, buf, 40);
            parse(buf, n, r);
        } catch (Exception ignored) {
        } finally {
            try { s.close(); } catch (Exception ignored) { }
        }
        return r;
    }

    static void parse(byte[] b, int n, Result r) {
        // [0..3] NBSS, [4..7] protocol, [8] command, [9..12] status, ... [36] WordCount, [37..38] DialectIndex, [39] SecurityMode
        if (n < 40) return;
        boolean isSmb1 = (b[4] & 0xFF) == 0xFF && b[5] == 'S' && b[6] == 'M' && b[7] == 'B';
        if (!isSmb1) return;                          // e.g. SMB2 (0xFE 'SMB') => SMBv1 off
        if ((b[8] & 0xFF) != 0x72) return;            // not a negotiate response
        int status = (b[9] & 0xFF) | ((b[10] & 0xFF) << 8) | ((b[11] & 0xFF) << 16) | ((b[12] & 0xFF) << 24);
        int wordCount = b[36] & 0xFF;
        int dialectIndex = (b[37] & 0xFF) | ((b[38] & 0xFF) << 8);
        if (status != 0 || wordCount == 0 || dialectIndex == 0xFFFF) return; // server declined SMBv1
        r.smbV1Enabled = true;
        int securityMode = b[39] & 0xFF;
        r.signingReadable = true;
        r.signingRequired = (securityMode & 0x08) != 0;
    }

    private static int readAtLeast(InputStream in, byte[] buf, int min) throws java.io.IOException {
        int total = 0;
        while (total < min && total < buf.length) {
            int c = in.read(buf, total, buf.length - total);
            if (c < 0) break;
            total += c;
        }
        return total;
    }

    public static List<Finding> toFindings(Result r) {
        List<Finding> out = new ArrayList<>();
        if (r.smbV1Enabled) {
            out.add(new Finding(Severity.HIGH, "Legacy protocol", "SMBv1 is enabled",
                    "SMBv1 is the protocol exploited by EternalBlue/WannaCry/NotPetya and should not be in use.",
                    "Disable SMBv1 (on Windows: remove the 'SMB 1.0/CIFS' feature; on NAS/Samba: set the minimum protocol to SMB2) and use SMB2/3.", PORT));
        }
        if (r.smbV1Enabled && r.signingReadable && !r.signingRequired) {
            out.add(new Finding(Severity.MEDIUM, "Legacy protocol", "SMB signing is not required",
                    "Without required SMB signing, sessions are open to relay/man-in-the-middle attacks.",
                    "Require SMB signing on the server and clients.", PORT));
        }
        return out;
    }
}
