# netscan-toolkit

Six small Wi-Fi and network tools for **Wear OS watches and Android phones**. They need **no root**.
Each app does one job; all of them share one engine (`netcore`).

<p align="center">
  <img src="docs/screenshots/lanfinder.png" width="220" alt="LanFinder on a OnePlus Watch 3: devices found on the network">
  &nbsp;&nbsp;
  <img src="docs/screenshots/airscan.png" width="220" alt="AirScan on a OnePlus Watch 3: nearby Wi-Fi networks">
  &nbsp;&nbsp;
  <img src="docs/screenshots/speedcheck.png" width="220" alt="SpeedCheck on a OnePlus Watch 3: ready to test">
</p>

| App | What it does | Watch extra |
|---|---|---|
| **AirScan** | Nearby Wi-Fi networks: signal, band, channel, security warnings (open, WEP, WPA1/TKIP, WPS), look-alike (evil-twin) alerts, channel crowding and best channel | Tile |
| **LinkMeter** | Your own connection: live signal graph, link speed, IP, router, DNS, router latency. Walk mode vibrates faster where the signal is stronger | Watch-face complication |
| **LanFinder** | Devices on your network: ICMP sweep, TCP knocks, mDNS, SSDP/UPnP, NetBIOS, reverse DNS, optional Pi-hole lab mode (MACs, makers). NEW-device badge, Wake-on-LAN, opens PortProbe | Tile |
| **PortProbe** | Port scan of one device (quick or ~1100 ports) with service banners and TLS certificate names; router audit of UPnP port forwards and admin services | – |
| **NetHealth** | Router latency, DNS, Pi-hole blocking, internet reachability, DNS bypass | Tile |
| **SpeedCheck** *(watch only)* | Internet speed test on [M-Lab NDT7](https://www.measurementlab.net/tests/ndt/ndt7/): nearest server, 10 s download + 10 s upload, ping, history. Holds a Wi-Fi performance lock (watch power-save otherwise throttles it) and keeps running if the watch returns to the watch face | Tile |

## What works without root, and what doesn't

Works: Wi-Fi scan results, connection info, ICMP echo through Android's unprivileged ping sockets, TCP connect scans,
UDP discovery (mDNS, SSDP, NetBIOS), DNS, HTTP(S).

Doesn't: monitor mode or packet capture (no client lists, deauth detection or handshakes), raw sockets
(no SYN scans or OS fingerprinting), other devices' MAC addresses (Android 10+ blocks the ARP table;
LanFinder fills this gap from NetBIOS replies or Pi-hole), the device's real MAC.

**Wear OS:** a paired watch normally routes traffic through the phone over Bluetooth and keeps Wi-Fi off. Every app
asks Android to bring Wi-Fi up (`ConnectivityManager.requestNetwork`) and binds every socket to that network,
so LAN traffic never goes out the Bluetooth proxy.

## Layout

```
netcore/    shared engine (pure JVM where possible, unit-tested) + Android helpers (Wi-Fi binding, ICMP, UI)
wearkit/    base class for the watch tiles
airscan/ linkmeter/ lanfinder/ portprobe/ nethealth/
            each with src/main (shared), src/wear (tile/complication, watch manifest), src/phone
speedcheck/  watch-only, uses OkHttp for the NDT7 WebSocket
build.ps1   Gradle wrapper with the JDK setup this machine needs
install.ps1 installs the wear or phone APKs over adb
```

No third-party UI framework: plain Android views built in code, adapted for round watch screens (crown scrolling)
and phones. The only libraries are AndroidX Wear Tiles/ProtoLayout and the complications data source (watch flavor).

## Build and install

```powershell
.\build.ps1
.\install.ps1 -Device wear     # or: -Device phone
```

See [TESTING.md](TESTING.md) for pairing the watch over wireless debugging, the on-device checklist,
Pi-hole lab mode setup and the current test status.

Requirements: Android SDK (compileSdk 36), JDK 17. minSdk 30 (Android 11), targetSdk 34.
