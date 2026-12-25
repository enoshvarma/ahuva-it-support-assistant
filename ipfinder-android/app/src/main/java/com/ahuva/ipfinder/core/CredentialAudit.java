package com.ahuva.ipfinder.core;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Authorized default-credential audit. Tests a short list of well-known factory logins against FTP and
 * HTTP Basic-auth services on devices the operator selects, to surface gear still on its default password.
 *
 * <p>Safeguards: it is only reachable from the UI after an explicit "I am authorized to test this network"
 * acknowledgement; it is rate-limited, bounded by a per-service attempt cap, fully cancellable, and logs every
 * attempt. It does not attempt SSH (needs a client app), performs no exploitation, and only reports which
 * default credential was accepted plus how to fix it.
 */
public final class CredentialAudit {
    private CredentialAudit() {}

    /** user/password pairs. "" password means empty; USER "anonymous" covers anonymous FTP. */
    public static final String[][] DEFAULT_CREDS = {
            {"admin", "admin"}, {"admin", "password"}, {"admin", ""}, {"admin", "1234"}, {"admin", "12345"},
            {"admin", "admin123"}, {"admin", "changeme"}, {"admin", "0000"}, {"root", "root"}, {"root", "admin"},
            {"root", ""}, {"root", "password"}, {"root", "12345"}, {"user", "user"}, {"guest", "guest"},
            {"support", "support"}, {"cisco", "cisco"}, {"ubnt", "ubnt"}, {"admin", "ubnt"}, {"pi", "raspberry"},
            {"service", "service"}, {"administrator", "administrator"}, {"anonymous", "ipfinder@example.com"},
    };

    public interface Listener {
        void onLog(String line);
        void onProgress(int done, int total);
    }

    public static final class Options {
        public int delayMs = 350;      // pause between attempts (rate limit)
        public int perServiceMax = 24; // cap attempts per service
        public int timeoutMs = 2500;
    }

    private static final int[] HTTP_PORTS = {80, 81, 8080, 8000, 8081, 8888, 5000, 8008};
    private static final int[] HTTPS_PORTS = {443, 8443, 5001};

    public static List<Finding> run(String ip, List<Integer> openPorts, Options opt, AtomicBoolean cancel, Listener l) {
        List<Finding> out = new ArrayList<>();
        if (opt == null) opt = new Options();
        log(l, "Authorized credential audit of " + ip + " — testing " + DEFAULT_CREDS.length + " default logins per service.");

        if (openPorts.contains(21)) auditFtp(ip, opt, cancel, l, out);
        for (int p : HTTP_PORTS) if (openPorts.contains(p) && !cancelled(cancel)) auditHttpBasic(ip, p, false, opt, cancel, l, out);
        for (int p : HTTPS_PORTS) if (openPorts.contains(p) && !cancelled(cancel)) auditHttpBasic(ip, p, true, opt, cancel, l, out);

        if (out.isEmpty()) log(l, "No default credentials accepted on the tested services.");
        else log(l, out.size() + " default credential(s) ACCEPTED — see findings.");
        return out;
    }

    // ------------------------------------------------------------------ FTP

    private static void auditFtp(String ip, Options opt, AtomicBoolean cancel, Listener l, List<Finding> out) {
        log(l, "FTP (21): checking…");
        if (!ftpHasBanner(ip, 21, opt.timeoutMs)) { log(l, "FTP (21): no FTP banner, skipping."); return; }
        int attempts = 0;
        for (String[] cred : DEFAULT_CREDS) {
            if (cancelled(cancel) || attempts >= opt.perServiceMax) break;
            attempts++;
            boolean ok = ftpTry(ip, 21, cred[0], cred[1], opt.timeoutMs);
            log(l, "FTP (21): " + cred[0] + "/" + show(cred[1]) + " → " + (ok ? "ACCEPTED" : "rejected"));
            if (ok) {
                boolean anon = cred[0].equalsIgnoreCase("anonymous");
                out.add(new Finding(Severity.CRITICAL, "Default credentials",
                        anon ? "FTP allows anonymous login" : "FTP accepts the default login " + cred[0] + "/" + show(cred[1]),
                        "The FTP service on port 21 accepted " + (anon ? "an anonymous login." : "a well-known default credential (" + cred[0] + "/" + show(cred[1]) + ")."),
                        "Set a strong, unique password (disable anonymous access), or replace FTP with SFTP/FTPS.", 21));
                break; // one confirmed default per service is enough
            }
            sleep(opt.delayMs, cancel);
        }
    }

    static boolean ftpHasBanner(String ip, int port, int timeoutMs) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(ip, port), timeoutMs);
            s.setSoTimeout(timeoutMs);
            String line = readLine(s.getInputStream());
            return line != null && line.startsWith("220");
        } catch (IOException e) {
            return false;
        } finally {
            closeQuietly(s);
        }
    }

    static boolean ftpTry(String ip, int port, String user, String pass, int timeoutMs) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(ip, port), timeoutMs);
            s.setSoTimeout(timeoutMs);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            if (!startsWith(readLine(in), "220")) return false;
            out.write(("USER " + user + "\r\n").getBytes("ISO-8859-1"));
            out.flush();
            String afterUser = readLine(in);
            if (startsWith(afterUser, "230")) return true;      // logged in with no password
            if (!startsWith(afterUser, "331")) return false;     // 331 = need password
            out.write(("PASS " + pass + "\r\n").getBytes("ISO-8859-1"));
            out.flush();
            return startsWith(readLine(in), "230");
        } catch (IOException e) {
            return false;
        } finally {
            closeQuietly(s);
        }
    }

    // ------------------------------------------------------------------ HTTP Basic

    private static void auditHttpBasic(String ip, int port, boolean tls, Options opt, AtomicBoolean cancel, Listener l, List<Finding> out) {
        String svc = (tls ? "HTTPS (" : "HTTP (") + port + ")";
        int[] probe = httpStatus(ip, port, tls, null, opt.timeoutMs);
        if (probe[0] != 401 || probe[1] != 1) {
            return; // only test where the server actually challenges with Basic auth
        }
        log(l, svc + ": Basic-auth challenge detected, testing defaults…");
        int attempts = 0;
        for (String[] cred : DEFAULT_CREDS) {
            if (cancelled(cancel) || attempts >= opt.perServiceMax) break;
            if (cred[0].equalsIgnoreCase("anonymous")) continue;
            attempts++;
            String auth = "Basic " + base64((cred[0] + ":" + cred[1]).getBytes(Charset.forName("ISO-8859-1")));
            int[] res = httpStatus(ip, port, tls, auth, opt.timeoutMs);
            boolean ok = res[0] > 0 && res[0] != 401;
            log(l, svc + ": " + cred[0] + "/" + show(cred[1]) + " → " + (res[0] <= 0 ? "error" : (ok ? "ACCEPTED (HTTP " + res[0] + ")" : "rejected")));
            if (ok) {
                out.add(new Finding(Severity.CRITICAL, "Default credentials",
                        "Web login accepts default " + cred[0] + "/" + show(cred[1]) + " on " + svc,
                        "The HTTP Basic-auth login on port " + port + " accepted a well-known default credential (" + cred[0] + "/" + show(cred[1]) + ").",
                        "Change the admin password to a strong, unique value and disable any default accounts.", port));
                break;
            }
            sleep(opt.delayMs, cancel);
        }
    }

    /** @return {statusCode or -1, basicChallengePresent 0/1} */
    static int[] httpStatus(String ip, int port, boolean tls, String authHeader, int timeoutMs) {
        Socket s = null;
        try {
            if (tls) {
                s = trustAllSocket(ip, port, timeoutMs);
            } else {
                s = new Socket();
                s.connect(new InetSocketAddress(ip, port), timeoutMs);
            }
            s.setSoTimeout(timeoutMs);
            StringBuilder req = new StringBuilder();
            req.append("GET / HTTP/1.1\r\nHost: ").append(ip).append("\r\nConnection: close\r\n")
               .append("User-Agent: AhuvaIPFinder/audit\r\nAccept: */*\r\n");
            if (authHeader != null) req.append("Authorization: ").append(authHeader).append("\r\n");
            req.append("\r\n");
            OutputStream out = s.getOutputStream();
            out.write(req.toString().getBytes("ISO-8859-1"));
            out.flush();
            InputStream in = s.getInputStream();
            // Read headers only.
            StringBuilder head = new StringBuilder();
            int c;
            long deadline = System.currentTimeMillis() + timeoutMs;
            while ((c = in.read()) >= 0 && System.currentTimeMillis() < deadline) {
                head.append((char) c);
                if (head.length() >= 4 && head.substring(head.length() - 4).equals("\r\n\r\n")) break;
                if (head.length() > 8192) break;
            }
            String text = head.toString();
            int status = -1;
            if (text.startsWith("HTTP/")) {
                int sp = text.indexOf(' ');
                if (sp > 0 && sp + 4 <= text.length()) {
                    try { status = Integer.parseInt(text.substring(sp + 1, sp + 4)); } catch (NumberFormatException ignored) { }
                }
            }
            boolean basic = text.toLowerCase(Locale.US).contains("www-authenticate:") && text.toLowerCase(Locale.US).contains("basic");
            return new int[]{status, basic ? 1 : 0};
        } catch (Exception e) {
            return new int[]{-1, 0};
        } finally {
            closeQuietly(s);
        }
    }

    private static Socket trustAllSocket(String ip, int port, int timeoutMs) throws Exception {
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, new TrustManager[]{new X509TrustManager() {
            @Override public void checkClientTrusted(java.security.cert.X509Certificate[] c, String a) { }
            @Override public void checkServerTrusted(java.security.cert.X509Certificate[] c, String a) { }
            @Override public java.security.cert.X509Certificate[] getAcceptedIssuers() { return new java.security.cert.X509Certificate[0]; }
        }}, null);
        Socket raw = new Socket();
        raw.connect(new InetSocketAddress(ip, port), timeoutMs);
        SSLSocket ssl = (SSLSocket) ctx.getSocketFactory().createSocket(raw, ip, port, true);
        ssl.startHandshake();
        return ssl;
    }

    // ------------------------------------------------------------------ helpers

    static String base64(byte[] data) {
        final String A = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i + 3 <= data.length) {
            int n = ((data[i] & 0xFF) << 16) | ((data[i + 1] & 0xFF) << 8) | (data[i + 2] & 0xFF);
            sb.append(A.charAt((n >> 18) & 63)).append(A.charAt((n >> 12) & 63)).append(A.charAt((n >> 6) & 63)).append(A.charAt(n & 63));
            i += 3;
        }
        int rem = data.length - i;
        if (rem == 1) {
            int n = (data[i] & 0xFF) << 16;
            sb.append(A.charAt((n >> 18) & 63)).append(A.charAt((n >> 12) & 63)).append("==");
        } else if (rem == 2) {
            int n = ((data[i] & 0xFF) << 16) | ((data[i + 1] & 0xFF) << 8);
            sb.append(A.charAt((n >> 18) & 63)).append(A.charAt((n >> 12) & 63)).append(A.charAt((n >> 6) & 63)).append('=');
        }
        return sb.toString();
    }

    private static String show(String pass) {
        return pass.isEmpty() ? "(blank)" : pass;
    }

    private static boolean startsWith(String s, String p) {
        return s != null && s.startsWith(p);
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') sb.append((char) c);
            if (sb.length() > 512) break;
        }
        return sb.length() == 0 && c < 0 ? null : sb.toString();
    }

    private static void sleep(int ms, AtomicBoolean cancel) {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (cancelled(cancel)) return;
            try { Thread.sleep(Math.min(50, ms)); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
        }
    }

    private static boolean cancelled(AtomicBoolean c) {
        return c != null && c.get();
    }

    private static void log(Listener l, String s) {
        if (l != null) l.onLog(s);
    }

    private static void closeQuietly(Socket s) {
        if (s != null) try { s.close(); } catch (IOException ignored) { }
    }

    public static List<String> defaultCredLabels() {
        List<String> out = new ArrayList<>();
        for (String[] c : DEFAULT_CREDS) out.add(c[0] + "/" + show(c[1]));
        return out;
    }
}
