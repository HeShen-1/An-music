# AnMusic v5 shared contract

Stage 0 freezes the interfaces below. Stage 1 workers start from the same Stage 0 commit on `main`.

## LAN protocol between pc-share and Android

`pc-share` generates a UUID v4 once, stores it as `deviceId` in `config.json` and reuses it across restarts and address changes. Encode it as 32 lowercase hexadecimal characters without hyphens. Use the same value on every channel. The access key remains required for authentication.

| Channel | v5 contract |
| --- | --- |
| UDP discovery | Keep `"magic":"ANMUSIC_PEER_V1"`, `"version":1` and all existing fields. Add optional `"deviceId":"<id>"` to the JSON reply. |
| mDNS TXT | Advertise `id=<deviceId>` alongside `root=/`, `version=1` and `key=1`. |
| Pairing URL | Append the optional `id` query parameter as in `anmusic-lan://host:port?name=...&key=...&root=/&id=<deviceId>`. |
| HTTP | Include `X-AnMusic-Device-Id: <deviceId>` in both `OPTIONS` and `PROPFIND` responses so Android can learn and bind the ID even for a manual IP or pairing URL without an ID. |

Android accepts legacy peers, URLs and saved sources without an ID. The ID defaults to `null` when unavailable.

For multiple shared folders, `/` is a virtual WebDAV root. A `PROPFIND /` with `Depth: 1` lists one child collection per configured folder, each under its unique display alias (for example, `/音乐/` and `/视频/`). Standard WebDAV clients and Android's `WebDavClient` follow the collection hrefs using existing WebDAV operations.

## Frozen Android types and signatures

In `MediaModels.kt`, append `val deviceId: String? = null` to each primary constructor of `WebDavSource`, `LanDiscoveredPeer` and `LanPairingInput`.

In `AnMusicViewModel.kt`, append these fields to `LibraryPlayback` in order.

```kotlin
val overlayCounts: Map<String, Int> = emptyMap(),
val overlayTrackCount: Int = 0
```

`libraryPlaybackOf(mixer)` counts every loaded overlay, including paused tracks and repeated URIs. It sets `overlayCounts` to `mixer.overlayTracks.groupingBy { it.media.uri }.eachCount()` and `overlayTrackCount` to `mixer.overlayTracks.size` (0–8). The existing `overlayUris` contains the distinct URIs.

The following public signatures on `AnMusicViewModel` are frozen.

```kotlin
fun closeVideoAndReturn()

suspend fun connectLanPc(
    name: String,
    baseUrl: String,
    accessKey: String,
    rootPath: String = "/",
    existingSourceId: String? = null,
    deviceId: String? = null
): String?
```

In Stage 0, `closeVideoAndReturn()` delegates to `closeVideo()` and `connectLanPc` accepts the optional ID without changing connection behavior. In Stage 1, `be-v5` implements video origin restoration and device ID binding behind these signatures.

## Stage 1 exclusive file ownership

| Worker | Worktree | Branch | Exclusive paths and test names |
| --- | --- | --- | --- |
| `pc-v5` | `.worktrees/pc` | `pc-v5-gui-multidir` | `pc-share/**` |
| `be-v5` | `.worktrees/be` | `be-v5-audio-remote` | `app/src/main/java/com/anmusic/player/audio/**`, `app/src/main/java/com/anmusic/player/data/**`, `app/src/main/java/com/anmusic/player/viewmodel/**`. Backend tests matching `*Backend*`, plus `MixerLogicTest.kt`, `PersistenceRepositoryTest.kt`, `V3PlaybackTest.kt`, `V4LanShareTest.kt`, `WebDavTransportTest.kt` and `V5BackendTest.kt`. |
| `fe-v5` | `.worktrees/fe` | `fe-v5-ui-video-mixer` | `app/src/main/java/com/anmusic/player/ui/**`. Frontend tests matching `Frontend*`, plus `V5FrontendUiTest.kt`. |

**`MediaModels.kt` is frozen after Stage 0.** No Stage 1 worker may edit it. Each worker edits only its assigned files and preserves the shared signatures.
