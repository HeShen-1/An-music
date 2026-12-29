# AnMusic v4 Contract: LAN PC Key-Protected Folder Share & Remote Image Viewer

## 1. Goals & User-Confirmed Requirements
1. **Windows PC Share Tool (`pc-share/`)**:
   - Standalone zero-dependency Go binary cross-compiled for **Windows x64** (`anmusic-share.exe`), also runnable on Linux/macOS for development/testing.
   - Read-only sharing of one user-specified folder (strict path & symlink sandbox — zero write/delete endpoints, zero directory escape).
   - **Dual key modes**:
     - **Default (fixed key)**: Auto-generated readable high-entropy key (`XXXX-XXXX-XXXX`, Crockford-style unambiguous charset) saved in user config (`%APPDATA%\AnMusicShare\config.json` on Windows, `~/.config/AnMusicShare/config.json` on Linux/macOS, mode `0600`), reusable across restarts; supports `--key <custom>` and `--reset-key`.
     - **Ephemeral mode (`--ephemeral` / `-e`)**: Fresh random key generated every launch, never saved to disk.
   - **Windows ergonomics**:
     - Drag-and-drop a folder onto `anmusic-share.exe` (positional `os.Args[1]`), or pass `--dir <path>`, or double-click without args (remembers last shared folder in config or prompts interactively in console, and pauses before exit on error so console doesn't flash-close on Windows).
   - **Dual LAN auto-discovery** (same Wi-Fi):
     - Standard **mDNS / DNS-SD** (`_anmusic-dav._tcp.local.`, UDP `224.0.0.251:5353`, pure Go stdlib).
     - Fallback **LAN UDP probe responder** on UDP port `9837`: accepts probe packet `ANMUSIC_DISCOVER_V1` and replies with compact JSON `{"magic":"ANMUSIC_PEER_V1","version":1,"name":"...","port":9836,"root":"/","keyRequired":true}`.
   - **Pairing code printed on startup**:
     - Keyless address: `anmusic-lan://<ip>:<port>?name=<url-encoded-name>`
     - Full pairing code (copy-paste one-shot): `anmusic-lan://<ip>:<port>?name=<url-encoded-name>&key=<key>`
   - **Protocol (Standard Read-Only WebDAV + Range Streaming)**:
     - `OPTIONS` → `DAV: 1`, `Allow: OPTIONS, PROPFIND, GET, HEAD`
     - `PROPFIND` (Depth `0` or `1`) → HTTP `207 Multi-Status` XML (`DAV:` namespace with `href`, `displayname`, `getcontentlength`, `getcontenttype`, `resourcetype` collection for dirs), strictly serving directories + supported audio/video/image files.
     - `GET` / `HEAD` → `http.ServeContent` with RFC 7233 `Range` & `Accept-Ranges: bytes` for instant video/audio scrubbing and image loading.
     - All mutating methods (`PUT`, `DELETE`, `MKCOL`, `MOVE`, `COPY`, `PROPPATCH`) → `405 Method Not Allowed`.
     - Auth: HTTP Basic Auth (username ignored or `anmusic`, password compared in constant time with access key). Unauthorized returns `401 Unauthorized` with `WWW-Authenticate: Basic realm="AnMusicShare"`. Per-IP brute-force limiter: 5 consecutive failures → 30s lockout (`429 Too Many Requests`).

2. **Android App (`AnMusic`)**:
   - **Remote Tab (`LibraryTab.WEBDAV`, label `"远程"`)**:
     - Unifies **「局域网电脑」** (auto-discovered online PCs + paste pairing code / manual connect + saved PCs) and **「WebDAV 网盘」** (existing OpenList/AList/NAS cloud drives).
     - Auto-discovery runs ONLY while the user is viewing the Remote source list (started/stopped via lifecycle `DisposableEffect`), combining Android `NsdManager` (`_anmusic-dav._tcp.`) + UDP broadcast probe (`9837`) with `WifiManager.MulticastLock`.
     - Tapping a discovered PC opens a minimalist 1-field key dialog (`访问密钥`, with test & connect). Pasting a pairing code (`anmusic-lan://...`) auto-fills address/name (and key if present).
     - Saved LAN PC keys are stored encrypted in `EncryptedCredentialStore` (Android Keystore AES-256-GCM), identical to WebDAV passwords.
     - On HTTP `401` inside a remote directory (e.g. PC restarted with `--ephemeral`), shows an inline **「更新密钥」** button next to **「重试」**.
   - **Remote Image Support (PC Folders + WebDAV Cloud Drives)**:
     - `WebDavClient.parse` includes image files (`.jpg`, `.jpeg`, `.png`, `.webp`, `.gif`, `.bmp`, `.heic`, `.heif` or `image/*` MIME) as `WebDavEntry(..., mediaItem = null, isImage = true)`.
     - Images NEVER produce a `LocalMediaItem` and NEVER enter audio mixer, video queue, playlists, or recommendations.
     - Authenticated `RemoteImageLoader` fetches via `DavTransport` (origin-scoped auth, safe redirects, encrypted credential lookup), caches in bounded `LruCache` (thumbnail + full-size), caps concurrency (`Semaphore(3)`), decodes downsampled via `ImageDecoder` (API 28+) / two-pass `BitmapFactory` (API 26–27) with a 20 MB byte ceiling, and cancels in-flight OkHttp `Call` on coroutine cancellation.
     - Remote directory browser displays image thumbnails (48dp rounded thumbnails in list, optional filter chips `全部` / `音视频` / `图片` when folder has images, plus compact image grid toggle when viewing images).
     - Tapping an image opens a fullscreen monochrome **RemoteImageViewer** overlay (pinch zoom 1x–5x, double-tap 1x ↔ 2.5x, pan when zoomed, horizontal swipe prev/next image at 1x, single-tap top bar toggle with filename + `index / total` + close, `BackHandler` closes viewer). **NEVER interrupts background audio/mixer playback.**

---

## 2. Frozen Shared Wire Protocol

### 2.1 Discovery Constants
- mDNS Service Type: `_anmusic-dav._tcp.` (DNS-SD full name `_anmusic-dav._tcp.local.`)
- Default HTTP/WebDAV Port: `9836`
- UDP Discovery Port: `9837`
- UDP Probe Payload (UTF-8): `ANMUSIC_DISCOVER_V1`
- UDP Reply Payload (UTF-8 JSON):
  ```json
  {
    "magic": "ANMUSIC_PEER_V1",
    "version": 1,
    "name": "DESKTOP-HOME",
    "port": 9836,
    "root": "/",
    "keyRequired": true
  }
  ```
  Android derives the peer's IP from the UDP packet's `DatagramPacket.address.hostAddress` (never trusting an unverified self-reported IP if missing/mismatching).

### 2.2 Pairing Code Format
- Scheme: `anmusic-lan`
- Full form: `anmusic-lan://<host>:<port>?name=<url-encoded>&key=<url-encoded>&root=/`
- Keyless form: `anmusic-lan://<host>:<port>?name=<url-encoded>`
- Shorthand accepted by parser: `http://<host>:<port>` or `<host>:<port>` (defaults: `port = 9836`, `name = host`, `root = "/"`, `key = ""`)
- Default WebDAV username for LAN PC sources: `"anmusic"`

---

## 3. Frozen Android Models & ViewModel Signatures

### 3.1 `MediaModels.kt`
- `WebDavSource`: adds `val isLanPc: Boolean = false`
- `WebDavEntry`: adds `val isImage: Boolean = false`
- `LanDiscoveredPeer`:
  ```kotlin
  data class LanDiscoveredPeer(
      val name: String,
      val host: String,
      val port: Int,
      val rootPath: String = "/",
      val version: Int = 1,
      val keyRequired: Boolean = true
  ) {
      val addressKey: String get() = "$host:$port"
      val baseUrl: String get() = "http://$host:$port"
  }
  ```
- `LanPairingInput`:
  ```kotlin
  data class LanPairingInput(
      val name: String,
      val baseUrl: String,
      val rootPath: String = "/",
      val key: String = "",
      val host: String = "",
      val port: Int = 9836
  )
  ```

### 3.2 `LanPairing.kt`
- `LanPairing.DEFAULT_PORT = 9836`
- `LanPairing.DISCOVERY_UDP_PORT = 9837`
- `LanPairing.MDNS_SERVICE_TYPE = "_anmusic-dav._tcp."`
- `LanPairing.DEFAULT_USERNAME = "anmusic"`
- `LanPairing.SCHEME = "anmusic-lan"`
- `LanPairing.parse(raw: String): Result<LanPairingInput>`

### 3.3 `AnMusicViewModel.kt`
- `LibraryTab.WEBDAV` label: `"远程"`
- `AppUiState` fields:
  - `val discoveredLanPeers: List<LanDiscoveredPeer> = emptyList()`
  - `val isDiscoveringLanPeers: Boolean = false`
- Public methods:
  - `fun startLanDiscovery()`
  - `fun stopLanDiscovery()`
  - `fun refreshLanDiscovery()`
  - `suspend fun connectLanPc(name: String, baseUrl: String, accessKey: String, rootPath: String = "/", existingSourceId: String? = null): String?`
  - `suspend fun updateWebDavPassword(sourceId: String, newPassword: String): String?`
  - `suspend fun loadRemoteImage(sourceId: String, fullUrl: String, maxDimensionPx: Int): Bitmap?`

---

## 4. Parallel Workstream File Ownership (Zero Overlap)

| Workstream | Branch / Worktree | Owned Files (Exclusive) |
|---|---|---|
| **PC (`pc-share`)** | `pc-v4-lan-share` / `.worktrees/pc` | `pc-share/**` |
| **Android BE (`be`)** | `be-v4-lan-share` / `.worktrees/be` | `app/src/main/AndroidManifest.xml`, `app/src/main/java/com/anmusic/player/data/AppPersistenceRepository.kt`, `app/src/main/java/com/anmusic/player/data/WebDavClient.kt`, `app/src/main/java/com/anmusic/player/data/LanPairing.kt`, `app/src/main/java/com/anmusic/player/data/LanDiscoveryManager.kt`, `app/src/main/java/com/anmusic/player/data/RemoteImageLoader.kt`, `app/src/main/java/com/anmusic/player/viewmodel/AnMusicViewModel.kt`, `app/src/test/java/com/anmusic/player/V4LanShareTest.kt` |
| **Android FE (`fe`)** | `fe-v4-lan-share` / `.worktrees/fe` | `app/src/main/java/com/anmusic/player/ui/AnMusicRoot.kt`, `app/src/main/java/com/anmusic/player/ui/screens/LibraryScreen.kt`, `app/src/main/java/com/anmusic/player/ui/components/RemoteImageViewer.kt`, `app/src/test/java/com/anmusic/player/FrontendV4RemoteUiTest.kt` |

Frozen shared file NOT edited by parallel workers: `app/src/main/java/com/anmusic/player/model/MediaModels.kt`.
