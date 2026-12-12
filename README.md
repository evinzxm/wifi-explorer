# WiFi Explorer

Native Android LAN discovery and TCP service scanner.

## Initial scope
- Discover responding IPv4 hosts on the current Wi-Fi subnet.
- Scan common TCP ports first, then the remaining TCP ports 1–65535.
- Display open TCP ports and best-effort service labels.
- No credential guessing, exploitation, or authentication bypass.
- Later milestones: authorized SMB/SFTP/FTP connections and remote file browsing.

## Build
Push to `main` or run **Build WiFi Explorer APK** from GitHub Actions. Download the `WiFi-Explorer-debug-apk` artifact.

## Requirements
Android 8.0+ (API 26+). Scan only networks you own or are authorized to assess. Router client isolation and Android network permissions may limit discovery.