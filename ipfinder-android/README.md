# Ahuva IP Finder (Android)

A fast LAN scanner **and network security auditor** for Android, in the spirit of Advanced IP Scanner. It lists every
device on your Wi-Fi, Ethernet, hotspot or VPN network with its name, IP, MAC, manufacturer, device type and open
services; flags security weaknesses with fix-it advice; and opens each service in the right app.

**[Download APK](https://github.com/enoshvarma/ahuva-it-support-assistant/releases/download/ipfinder-latest/ahuva-ip-finder.apk)** · Android 5.0+ · about 0.7 MB · no ads, no tracking, runs entirely on your phone

## Features

| Area | What you get |
|---|---|
| Scan | Auto-detects your subnet (Wi-Fi, Ethernet, hotspot, USB tether, VPN). Accepts any range: `192.168.1.0/24`, `192.168.1.1-254`, `10.0.0.1-10.0.1.255`, `192.168.1.*`, lists or hostnames. A /24 finishes in about 5 s. |
| Discovery | ICMP ping, TCP probes (finds hosts that block ping), NetBIOS, mDNS/Bonjour, UPnP/SSDP, reverse DNS, ARP |
| Device info | Name, IP, MAC, manufacturer (IEEE OUI database, 40k vendors), model, device type, OS guess, workgroup, logged-on user, web page title, SSH/FTP banners, TLS certificate, SNMP sysDescr |
| **Security audit** | Risk score + severity breakdown for the whole network. Flags exposed/legacy/unauthenticated services (Telnet, SMBv1, RDP, VNC, ADB, open Redis/Mongo/DBs, UPnP…), TLS problems (TLS 1.0/1.1, weak ciphers, expired/self-signed/short-key certs), and SNMP default community strings — **each with a plain-English fix.** |
| **Credential audit** | *Authorized-use only, gated + rate-limited:* tests well-known factory default logins (admin/admin, etc.) against FTP and HTTP Basic-auth to find gear still on its default password. No SSH, no exploitation; you confirm authorization before each run. |
| Services | Checks about 70 common ports on every host: HTTP(S), SSH, Telnet, RDP, VNC, SMB, FTP, RTSP, printers, databases, MQTT, Plex and more |
| Open in apps | One tap opens a service in whichever installed app handles it: browser, SSH/Telnet client (Termius, JuiceSSH, ConnectBot), Microsoft Remote Desktop, VNC viewer, file manager (SMB/FTP), VLC (RTSP). "Open with…" and custom URIs cover anything else. |
| Tools | Full port scanner (1-65535), ping, **MTR** (traceroute + per-hop loss), traceroute, **SNMP** device query, DNS lookup, **DNS records** (A/AAAA/MX/NS/TXT/CNAME/SRV), Wake-on-LAN, network info (SSID, signal, gateway, DNS, public IP), subnet calculator |
| Organise | Favorites, rename, notes, NEW badge for devices not seen before, **⚠ Risks filter**, search, filters, sort, last scan saved |
| Export | Device list and **security report** as HTML, CSV (Excel), JSON or plain text. Share or save to a file. |
| Look | Dark or light theme (or follow the system); phones, tablets, Chromebooks, any orientation |

## Security auditing

Open **Security** from the menu, or tap **Security check** on any device. A security scan adds active checks (TLS, SMBv1,
SNMP default community) to normal discovery; passive rules flag risky services from what the scan already saw. Every
finding has a severity (Critical → Info) and a remediation step, and you can export a full report.

The **credential audit** is opt-in and for authorized networks only: it's hidden behind an acknowledgement in Settings
and a confirmation before every run, is rate-limited with a per-service attempt cap, logs every attempt, and only tests
FTP and HTTP Basic-auth with a short default-password list. It never attempts SSH and never exploits anything — it just
tells you which device is still on its factory password, and how to fix it. Only run it on networks you own or are
explicitly authorized to test.

## Android limits worth knowing

- **MAC addresses on Android 10+.** Android blocks every non-root app from reading the ARP table. The app still
  gets MACs from NetBIOS (Windows, Samba, NAS) and mDNS (Apple devices and more). Other devices show their IP and name only.
  On Android 9 and older, every MAC is shown.
- **Remote shutdown** of Windows PCs (an Advanced IP Scanner feature) uses Windows RPC and admin credentials. It isn't
  possible from Android, so it isn't included. RDP, SSH and the web UI open in the matching apps instead.
- **Wi-Fi name (SSID).** Android only reveals it to apps with location permission. The app asks for it only when you tap
  *Show Wi-Fi name* in Network info.

## Build

```bash
cd ipfinder-android
./gradlew assembleRelease      # app/build/outputs/apk/release/app-release.apk
./gradlew testReleaseUnitTest lintRelease
```

There are no third-party runtime dependencies (plain Android SDK, Java 8 language level). `minSdk 21`, `targetSdk 35`.
It ships as one universal APK that runs on every CPU (arm, arm64, x86, x86_64).

CI (`.github/workflows/build-ipfinder.yml`) runs unit tests, lint and a signed release build. Then it installs the APK on
Android 5.0, 10 and 14 emulators, runs a real scan, opens every screen and monkey-tests the UI. On `main` it publishes
the APK to the `ipfinder-latest` release.

### Release signing

For updates to install over an existing copy, every build must use the same key. Create one once:

```bash
keytool -genkeypair -keystore ipfinder.keystore -alias ipfinder -keyalg RSA -keysize 3072 -validity 10000
base64 -w0 ipfinder.keystore   # copy the output
```

Then add these repository secrets: `IPFINDER_KEYSTORE_B64` (the base64 text), `IPFINDER_KEYSTORE_PASSWORD`,
`IPFINDER_KEY_ALIAS` (`ipfinder`) and optionally `IPFINDER_KEY_PASSWORD`. Without them, CI signs with a one-off key and
prints a warning. For local release builds, put `storeFile`, `storePassword`, `keyAlias` and `keyPassword` in
`ipfinder-android/keystore.properties` (git-ignored).

## Privacy

Everything runs on the phone. There are no accounts, analytics or uploads. The only request to the internet is the
optional *Public IP* button (api.ipify.org).
