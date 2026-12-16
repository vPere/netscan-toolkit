# Build, install and test

Five small Wi-Fi/network apps that need no root. Each one builds in two flavors from the same code:
**wear** (OnePlus Watch 3, with tiles/complications) and **phone** (Nothing Phone 1).

| App | What it does | Wear extra |
|---|---|---|
| **AirScan** | Nearby Wi-Fi networks: signal, band, channel, security warnings, look-alike (evil twin) alerts, channel crowding and best channel | Tile: networks nearby, best channels |
| **LinkMeter** | Your own connection: live signal graph, link speed, IP, router, DNS, router latency. Walk mode buzzes faster where the signal is stronger | Complication: signal (gauge or text) |
| **LanFinder** | Devices on your network: ping sweep, port knocks, mDNS, UPnP, NetBIOS, reverse DNS, optional Pi-hole lab mode. NEW badge, Wake-on-LAN, opens PortProbe | Tile: devices online, new ones |
| **PortProbe** | Port scan of one device (quick 39 / full ~1100 ports) with service banners; router audit (UPnP port forwards, admin services) | – |
| **NetHealth** | Router latency, DNS, Pi-hole blocking, internet, DNS bypass; internet speed (Cloudflare) and LAN speed (iperf3 at 192.168.1.252) | Tile: overall status |


## Build

```powershell
.\build.ps1
```

APKs end up in `<app>\build\outputs\apk\<wear|phone>\debug\`. Unit tests: `.\build.ps1 :netcore:testDebugUnitTest`.
Live LAN tests (from a PC on the home network): `$env:NETAPPS_LAN=1; .\build.ps1 :netcore:testDebugUnitTest --rerun-tasks`.

## Install

**Watch:** Settings → System → About → tap the build number 7 times. Then Developer options → Wireless debugging → Pair new device:

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" pair <watch-ip>:<pair-port> <code>
```
```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" connect <watch-ip>:<port>
```
```powershell
.\install.ps1 -Device wear
```

**Phone:** enable USB debugging, plug it in, then:

```powershell
.\install.ps1 -Device phone
```

**Optional: lift Android's limit of 4 Wi-Fi scans every 2 minutes (watch and phone):**

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" shell settings put global wifi_scan_throttle_enabled 0
```

**Optional: Pi-hole lab mode in LanFinder** (MAC addresses, makers, hostnames). Create an *app password* in the
Pi-hole web UI (Settings → Web interface / API → Configure app password), then send it over adb instead of typing it on the watch:

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" shell am start -n dev.watchlab.lanfinder/.SettingsActivity --es lab on --es url http://192.168.1.250 --es password "<app-password>"
```

## On-device checklist (do these in order)

Watch logs while testing: `adb logcat -s Icmp netapps AndroidRuntime`.

1. **ICMP ping (most important unknown).** Open LanFinder and scan. If the note *"Ping isn't available here"* appears,
   the watch refused the unprivileged ICMP socket; scanning still works with port knocks but finds fewer devices.
   Logcat tag `Icmp` says why.
2. **Wi-Fi while paired with the phone.** Keep the phone nearby (Bluetooth connected) and Wi-Fi on in the watch's settings.
   LanFinder should still find devices: the app asks Android to bring Wi-Fi up and binds every socket to it.
   If it says *"Wi-Fi didn't connect"*, check that the watch has joined your home network.
3. **AirScan.** Location must be on. Networks should list; *Channels* shows the 2.4 GHz chart. Your network gets a ✓
   once the watch has connected to it (that's what the look-alike check compares against).
4. **LinkMeter.** The signal updates every second; *Start walk mode* vibrates faster near the router. Add the
   *Wi-Fi signal* complication to a watch face. It shows "--" whenever the watch's Wi-Fi is down, which is
   normal while it's paired with the phone over Bluetooth.
5. **Tiles.** After each app has run once, add the AirScan, LanFinder and NetHealth tiles. They show the last result; tapping opens the app.
6. **LanFinder → PortProbe.** Open a device and tap *Port scan*: PortProbe should open on that address.
7. **PortProbe → Router audit.** Should show UPnP ON and the mapping below.
8. **NetHealth.** Checks run on open. Try *Internet* and *LAN* speed (the watch's Wi-Fi will be far slower than the PC's).
9. Repeat 1–8 on the phone with the phone APKs (no tiles/complication there).

## Test status

**Engine, from a PC on the LAN (2026-12-16):** iperf3 client (673 Mbit/s down / 948 up), Cloudflare download,
Pi-hole DNS and blocking detection, reverse DNS, mDNS, SSDP/UPnP descriptions, UPnP router audit,
port scan with banners, health checks, full LAN scan (8 devices in 8 s without ping). 13 unit tests pass.

**On the OnePlus Watch 3 (2026-12-16):**

| Check | Result |
|---|---|
| Wi-Fi request while paired over Bluetooth | ✅ Wear OS turned Wi-Fi on for the app and joined the home network (the first try hit the old 15 s timeout, now 30 s) |
| Unprivileged ICMP ping | ✅ works; LanFinder found 14 devices vs 8 from the PC |
| AirScan | ✅ 17 networks, security warnings |
| LinkMeter | ✅ live signal, link details, router latency over ICMP (7 ms), walk-mode vibration at the expected rate |
| NetHealth checks | ✅ all checks run |
| NetHealth LAN speed (iperf3) | ❌ download read 0 Mbit/s, then the upload couldn't connect to the server: **open issue** |
| PortProbe, router audit, tiles, complication, Wake-on-LAN, Pi-hole lab mode | not tested yet |
| Phone flavor (Nothing Phone 1) | not tested yet |

Fixed after the watch test, not yet re-tested on the device: 30 s Wi-Fi timeout, a warm second ping pass for
accurate RTTs (the first sweep's times include ARP lookups), and PCs running Spotify no longer show as speakers.
