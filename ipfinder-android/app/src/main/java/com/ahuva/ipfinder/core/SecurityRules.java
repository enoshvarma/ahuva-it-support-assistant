package com.ahuva.ipfinder.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Passive security analysis: turns what a scan already learned (open ports, banners, device type, names)
 * into findings with remediation. No extra network traffic — active checks live in {@link TlsAudit},
 * {@link SmbProbe}, {@link Snmp} and {@link CredentialAudit}, which contribute their own findings.
 */
public final class SecurityRules {
    private SecurityRules() {}

    private static final class Rule {
        final Severity sev;
        final String category, title, detail, fix;
        Rule(Severity sev, String category, String title, String detail, String fix) {
            this.sev = sev; this.category = category; this.title = title; this.detail = detail; this.fix = fix;
        }
    }

    private static final Map<Integer, Rule> PORT_RULES = new HashMap<>();

    private static void rule(int port, Severity s, String cat, String title, String detail, String fix) {
        PORT_RULES.put(port, new Rule(s, cat, title, detail, fix));
    }

    static {
        rule(23, Severity.HIGH, "Cleartext protocol", "Telnet is open",
                "Telnet sends logins and commands in clear text; anyone on the path can read them.",
                "Disable Telnet and use SSH (port 22) instead.");
        rule(21, Severity.MEDIUM, "Cleartext protocol", "FTP is open",
                "Plain FTP transfers credentials and files without encryption.",
                "Switch to SFTP (over SSH) or FTPS, or disable FTP if unused.");
        rule(2323, Severity.HIGH, "Cleartext protocol", "Telnet (alt port) is open",
                "Port 2323 is a common alternate Telnet port and a frequent IoT-botnet target.",
                "Disable Telnet; if remote access is needed use SSH.");
        rule(3389, Severity.MEDIUM, "Exposed management", "Remote Desktop (RDP) is reachable",
                "RDP exposed on the network is a common brute-force and exploit target.",
                "Require Network Level Authentication, restrict RDP to a VPN, and keep Windows patched.");
        rule(5900, Severity.HIGH, "Exposed management", "VNC is reachable",
                "VNC is often unauthenticated or weakly authenticated and exposes the full desktop.",
                "Put VNC behind SSH/VPN, set a strong password, and disable it when unused.");
        rule(5901, Severity.HIGH, "Exposed management", "VNC (:1) is reachable",
                "A VNC display is exposed on the network.",
                "Tunnel VNC over SSH/VPN and require a strong password.");
        rule(5555, Severity.CRITICAL, "Exposed management", "Android Debug Bridge (ADB) is open",
                "Network ADB gives full, unauthenticated control of the device and is actively wormed.",
                "Disable 'ADB over network'/wireless debugging immediately.");
        rule(6379, Severity.CRITICAL, "Unauthenticated service", "Redis is reachable",
                "Redis defaults to no authentication and has well-known remote code execution vectors.",
                "Bind Redis to localhost, enable 'requirepass', and firewall port 6379.");
        rule(27017, Severity.HIGH, "Unauthenticated service", "MongoDB is reachable",
                "Exposed MongoDB instances are frequently found without authentication.",
                "Enable authentication, bind to localhost/trusted interfaces, and firewall port 27017.");
        rule(9200, Severity.HIGH, "Unauthenticated service", "Elasticsearch is reachable",
                "Elasticsearch exposed without security can leak or lose all indexed data.",
                "Enable the security features/authentication and restrict the port to trusted hosts.");
        rule(1433, Severity.HIGH, "Exposed database", "Microsoft SQL Server is reachable",
                "A database engine is reachable over the network.",
                "Restrict the port to application hosts, require strong auth, and prefer TLS.");
        rule(3306, Severity.HIGH, "Exposed database", "MySQL/MariaDB is reachable",
                "A database engine is reachable over the network.",
                "Bind to trusted interfaces, require strong credentials, and firewall port 3306.");
        rule(5432, Severity.HIGH, "Exposed database", "PostgreSQL is reachable",
                "A database engine is reachable over the network.",
                "Restrict pg_hba.conf/listen_addresses to trusted hosts and require TLS.");
        rule(1521, Severity.HIGH, "Exposed database", "Oracle DB is reachable",
                "A database listener is reachable over the network.",
                "Restrict the listener to application hosts and require strong authentication.");
        rule(2049, Severity.MEDIUM, "Exposed service", "NFS is reachable",
                "NFS exports can expose files; many setups trust the client's own user IDs.",
                "Export only to specific hosts, use NFSv4 with Kerberos, or disable NFS if unused.");
        rule(111, Severity.LOW, "Exposed service", "RPC portmapper is reachable",
                "rpcbind/portmapper reveals RPC services and can be abused for amplification.",
                "Firewall port 111 from untrusted networks.");
        rule(7547, Severity.MEDIUM, "Exposed management", "TR-069 (CWMP) is reachable",
                "The CPE WAN management port has a history of wormable flaws on consumer routers.",
                "Restrict TR-069 to your ISP's ACS, or disable remote management if you self-manage.");
        rule(9100, Severity.LOW, "Information exposure", "Raw printing (JetDirect) is open",
                "Port 9100 accepts raw print jobs and can leak documents or printer data.",
                "Restrict printing to trusted hosts/subnets.");
        rule(8291, Severity.LOW, "Exposed management", "MikroTik Winbox is reachable",
                "Winbox management is exposed; past versions had credential-disclosure flaws.",
                "Limit Winbox to trusted IPs and keep RouterOS updated.");
        rule(873, Severity.LOW, "Exposed service", "rsync daemon is open",
                "An rsync daemon can expose module contents if not restricted.",
                "Require auth on rsync modules and firewall port 873.");
        rule(1900, Severity.LOW, "Exposed service", "UPnP (SSDP) is enabled",
                "UPnP can let any LAN device open firewall holes and has been abused for reflection.",
                "Disable UPnP on the router unless a specific app needs it.");
        rule(37777, Severity.MEDIUM, "Exposed management", "Dahua DVR port is open",
                "The Dahua/NVR management port is a frequent botnet and exploit target.",
                "Put the recorder behind a VPN, change default credentials, and update firmware.");
    }

    public static List<Finding> analyze(Device d) {
        List<Finding> out = new ArrayList<>();
        List<Integer> ports;
        String type, netbios, banners;
        synchronized (d) {
            ports = new ArrayList<>(d.openPorts);
            type = d.type;
            netbios = d.netbiosName;
            banners = String.valueOf(d.banners.values()).toLowerCase(Locale.US);
        }
        for (int p : ports) {
            Rule r = PORT_RULES.get(p);
            if (r != null) out.add(new Finding(r.sev, r.category, r.title, r.detail, r.fix, p));
        }

        // SMBv1 is decided by the active probe; passively, SMB open on a device is context.
        boolean http = false, https = false;
        for (int p : ports) {
            if (Ports.isHttp(p)) http = true;
            if (Ports.isHttps(p)) https = true;
        }
        boolean mgmtSurface = DeviceType.ROUTER.equals(type) || DeviceType.NETWORK.equals(type)
                || DeviceType.PRINTER.equals(type) || DeviceType.CAMERA.equals(type)
                || DeviceType.NAS.equals(type) || DeviceType.IOT.equals(type);
        if (http && !https && mgmtSurface) {
            out.add(new Finding(Severity.LOW, "Cleartext protocol", "Management web interface over plain HTTP",
                    "This device's web interface is served without TLS, so the admin password crosses the network in clear text.",
                    "Enable HTTPS on the device, or only administer it from a trusted, wired network.", 80));
        }
        if (DeviceType.CAMERA.equals(type) && (ports.contains(554) || ports.contains(8554) || http)) {
            out.add(new Finding(Severity.MEDIUM, "IoT exposure", "IP camera / recorder exposed on the LAN",
                    "Cameras and DVRs are prime botnet targets when they keep default passwords or old firmware.",
                    "Change the default password, update firmware, and keep the camera off the internet (VPN only)."));
        }
        // FTP that advertises anonymous access in its banner.
        if (ports.contains(21) && banners.contains("anonymous")) {
            out.add(new Finding(Severity.HIGH, "Weak authentication", "Anonymous FTP appears to be allowed",
                    "The FTP banner suggests anonymous login is accepted, exposing files to anyone on the network.",
                    "Disable anonymous FTP access.", 21));
        }
        return out;
    }

    /** Rolls a device's findings into a single network-wide severity score (0-100, higher = worse). */
    public static int riskScore(Iterable<Device> devices) {
        int worst = 0, sum = 0, n = 0;
        for (Device d : devices) {
            synchronized (d) {
                for (Finding f : d.findings) {
                    sum += f.severity.score;
                    worst = Math.max(worst, f.severity.score);
                    n++;
                }
            }
        }
        if (n == 0) return 0;
        // Weighted toward the worst finding, nudged up by volume.
        int volume = Math.min(30, sum);
        return Math.min(100, worst * 7 + volume);
    }
}
