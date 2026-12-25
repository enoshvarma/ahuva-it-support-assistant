package com.ahuva.ipfinder.core;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Inspects a TLS service: negotiated protocol and cipher, certificate subject/issuer/validity, and whether the
 * server still accepts legacy TLS 1.0/1.1. Certificates are captured for inspection only and never trusted, so
 * no data is ever exchanged over an unverified channel.
 */
public final class TlsAudit {
    private TlsAudit() {}

    public static final class Result {
        public boolean connected;
        public String protocol;     // negotiated, e.g. TLSv1.2
        public String cipher;
        public String subject;
        public String issuer;
        public boolean selfSigned;
        public long notAfter;       // epoch millis, 0 if unknown
        public int keyBits;
        public boolean legacyTls10;
        public boolean legacyTls11;

        public String summary() {
            StringBuilder sb = new StringBuilder();
            if (protocol != null) sb.append(protocol);
            if (cipher != null) sb.append(sb.length() > 0 ? " · " : "").append(cipher);
            if (subject != null) sb.append(sb.length() > 0 ? " · " : "").append("CN=").append(subject);
            return sb.toString();
        }
    }

    public static Result audit(String host, int port, int timeoutMs) {
        Result r = new Result();
        final X509Certificate[][] chain = new X509Certificate[1][];
        TrustManager tm = new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] c, String a) throws CertificateException { throw new CertificateException(); }
            @Override public void checkServerTrusted(X509Certificate[] c, String a) { chain[0] = c; }
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        };
        Socket raw = new Socket();
        try {
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[]{tm}, null);
            raw.connect(new InetSocketAddress(host, port), timeoutMs);
            raw.setSoTimeout(timeoutMs);
            SSLSocket ssl = (SSLSocket) ctx.getSocketFactory().createSocket(raw, host, port, true);
            ssl.setUseClientMode(true);
            try {
                SSLParameters p = ssl.getSSLParameters();
                ssl.setSSLParameters(p);
            } catch (Exception ignored) {
            }
            try {
                ssl.startHandshake();
                r.connected = true;
                r.protocol = ssl.getSession().getProtocol();
                r.cipher = ssl.getSession().getCipherSuite();
            } catch (Exception e) {
                // Handshake may fail validation after the certs are captured; that's fine.
            } finally {
                try { ssl.close(); } catch (Exception ignored) { }
            }
            if (chain[0] != null && chain[0].length > 0) {
                X509Certificate cert = chain[0][0];
                r.subject = cn(cert.getSubjectX500Principal().getName());
                r.issuer = cn(cert.getIssuerX500Principal().getName());
                r.selfSigned = cert.getSubjectX500Principal().equals(cert.getIssuerX500Principal());
                r.notAfter = cert.getNotAfter() != null ? cert.getNotAfter().getTime() : 0;
                try {
                    java.security.PublicKey pk = cert.getPublicKey();
                    if (pk instanceof java.security.interfaces.RSAPublicKey)
                        r.keyBits = ((java.security.interfaces.RSAPublicKey) pk).getModulus().bitLength();
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        } finally {
            try { raw.close(); } catch (Exception ignored) { }
        }
        if (r.connected) {
            r.legacyTls10 = handshakeWith(host, port, "TLSv1", timeoutMs);
            r.legacyTls11 = handshakeWith(host, port, "TLSv1.1", timeoutMs);
        }
        return r;
    }

    /** True if the server completes a handshake restricted to the given legacy protocol (best effort). */
    private static boolean handshakeWith(String host, int port, String proto, int timeoutMs) {
        Socket raw = new Socket();
        try {
            SSLContext ctx = SSLContext.getInstance("TLS");
            TrustManager tm = new X509TrustManager() {
                @Override public void checkClientTrusted(X509Certificate[] c, String a) { }
                @Override public void checkServerTrusted(X509Certificate[] c, String a) { }
                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            };
            ctx.init(null, new TrustManager[]{tm}, null);
            raw.connect(new InetSocketAddress(host, port), timeoutMs);
            raw.setSoTimeout(timeoutMs);
            SSLSocket ssl = (SSLSocket) ctx.getSocketFactory().createSocket(raw, host, port, true);
            ssl.setUseClientMode(true);
            try {
                ssl.setEnabledProtocols(new String[]{proto}); // throws if the platform dropped this protocol
            } catch (IllegalArgumentException unsupported) {
                try { ssl.close(); } catch (Exception ignored) { }
                return false;
            }
            try {
                ssl.startHandshake();
                return true;
            } catch (Exception e) {
                return false;
            } finally {
                try { ssl.close(); } catch (Exception ignored) { }
            }
        } catch (Exception e) {
            return false;
        } finally {
            try { raw.close(); } catch (Exception ignored) { }
        }
    }

    public static List<Finding> toFindings(Result r, int port) {
        List<Finding> out = new ArrayList<>();
        if (!r.connected && r.subject == null) return out;
        if (r.legacyTls10 || r.legacyTls11) {
            String v = r.legacyTls10 && r.legacyTls11 ? "TLS 1.0 and 1.1" : r.legacyTls10 ? "TLS 1.0" : "TLS 1.1";
            out.add(new Finding(Severity.MEDIUM, "Weak TLS", "Obsolete " + v + " accepted",
                    "The service completes handshakes using " + v + ", which is deprecated and vulnerable to downgrade/padding attacks.",
                    "Disable TLS 1.0/1.1 on the service and allow only TLS 1.2+.", port));
        }
        if (isWeakCipher(r.cipher)) {
            out.add(new Finding(Severity.HIGH, "Weak TLS", "Weak cipher negotiated (" + r.cipher + ")",
                    "The negotiated cipher suite uses obsolete/weak cryptography (RC4, 3DES, EXPORT, NULL or anonymous).",
                    "Configure the service to use modern AEAD ciphers (AES-GCM/ChaCha20) and disable weak suites.", port));
        }
        long now = System.currentTimeMillis();
        if (r.notAfter > 0 && r.notAfter < now) {
            out.add(new Finding(Severity.MEDIUM, "Certificate", "TLS certificate has expired",
                    "The certificate expired on " + fmt(r.notAfter) + ".",
                    "Renew/replace the certificate.", port));
        } else if (r.notAfter > 0 && r.notAfter - now < 30L * 24 * 3600 * 1000) {
            out.add(new Finding(Severity.LOW, "Certificate", "TLS certificate expires soon",
                    "The certificate expires on " + fmt(r.notAfter) + ".",
                    "Plan certificate renewal before it lapses.", port));
        }
        if (r.selfSigned) {
            out.add(new Finding(Severity.LOW, "Certificate", "Self-signed TLS certificate",
                    "The certificate is self-signed" + (r.subject != null ? " (CN=" + r.subject + ")" : "") + ", so clients can't verify the server's identity.",
                    "Install a certificate from a trusted CA (or your internal CA) where feasible.", port));
        }
        if (r.keyBits > 0 && r.keyBits < 2048) {
            out.add(new Finding(Severity.MEDIUM, "Certificate", "Weak certificate key (" + r.keyBits + "-bit RSA)",
                    "The certificate uses an RSA key smaller than 2048 bits.",
                    "Reissue the certificate with a 2048-bit (or larger) RSA or an ECDSA key.", port));
        }
        return out;
    }

    static boolean isWeakCipher(String c) {
        if (c == null) return false;
        String u = c.toUpperCase(Locale.US);
        return u.contains("_RC4_") || u.contains("3DES") || u.contains("DES_") || u.contains("NULL")
                || u.contains("EXPORT") || u.contains("_ANON_") || u.contains("_MD5");
    }

    private static String fmt(long t) {
        return new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new java.util.Date(t));
    }

    private static String cn(String dn) {
        if (dn == null) return null;
        Matcher m = Pattern.compile("CN=([^,]+)").matcher(dn);
        return m.find() ? m.group(1).trim() : dn;
    }
}
