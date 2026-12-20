# PermaLAN cloud layer map

Repo: `permalan-picker`. All paths below are relative to `src/main/kotlin/dev/permalan/` unless noted.

## 1. `StorageBackend` — `cloud/StorageBackend.kt:24-47`

```kotlin
data class RemoteFile(val path: String, val size: Long, val etag: String)                    // :3
data class Quota(val totalBytes: Long, val usedBytes: Long) { val freeBytes get() = ... }    // :5-7
data class Versioned(val bytes: ByteArray, val etag: String)                                 // :9
sealed class CasResult { data class Ok(val etag: String); data class Conflict(val currentEtag: String?) }  // :19-22 (currentEtag null = file absent)
interface StorageBackend {
    val id: String                                                       // provider id ("gdrive", "s3", ...)
    fun readSmall(path: String): Versioned?                              // null if absent
    fun writeIfMatch(path: String, bytes: ByteArray, expectedEtag: String?): CasResult  // expectedEtag==null => create-if-absent
    fun upload(path: String, file: Path, progress: (Long) -> Unit = {})  // unconditional, for immutable blobs
    fun readRange(path: String, offset: Long, length: Int): ByteArray
    fun download(path: String, target: Path)
    fun list(prefix: String): List<RemoteFile>
    fun listQuick(prefix: String): List<RemoteFile> = list(prefix)       // faster listing for tight polling loops
    fun delete(path: String)                                             // no error if absent
    fun quota(): Quota
    fun serverTimeMillis(): Long                                         // best estimate of server clock (epoch ms)
    val maxBlobBytes: Long get() = 64L shl 20                            // snapshot packs are cut to this size
    val uploadParallelism: Int get() = 1                                 // concurrent pack uploads
}
```

Atomicity semantics callers rely on:
- `writeIfMatch(path, expectedEtag: String?, bytes)`: compare-and-swap on `etag` (= Drive `version`). `Ok(etag)` only if our write won; `Conflict(currentEtag)` otherwise (null = absent). `expectedEtag == null` = "create only if absent" (first-writer-wins).
- `upload` is unconditional overwrite/create of a path; used only for immutable content-named packs and the icon. `delete` idempotent.
- `serverTimeMillis()` is the shared clock for lease expiry, handoff election, manifest GC age (`LeaseManager`, `HandoffElection`, `CloudGc`).
- Implementations: `LocalFolderBackend`, `DriveBackend`, `DropboxBackend`, `S3Backend`, `GoogleScriptBackend`, and `StripedBackend` (wraps a main backend + `volumes.json` clouds; everything except `worlds/<id>/packs/` goes to main, packs are placed by free space).

## 2. Backend callers outside `cloud/`

Paths are all under `worlds/<cloudId>/`. Sizes are typical JSON/small blobs unless noted.

| Caller | Path | Methods / frequency |
|---|---|---|
| Lease (host lock) `lease/LeaseManager.kt:20-203` (uses `writeIfMatch` at :70, :102, :155, :184) | `<root>/lease.json` (~1-2 KB `Lease` JSON, `lease/Lease.kt:13-27`) | `readSmall` + CAS `writeIfMatch`. Host heartbeat every 30 s (`host/HostSession.kt:67`), plus acquire/release/commitHead; joiners poll `status()` |
| Handoff election `join/HandoffElection.kt:66-68,185-234` | `<root>/handoff/<selfId>.json` (~100 B `{name,t,rnd}`) | CAS create `writeIfMatch(..., null)`; `list` + `readSmall` + `delete` every 2 s poll (`POLL_INTERVAL_MS=2000`, :39); also lease.json CAS |
| Packs upload `host/HostSession.kt:399,442-475,806-880` | `<root>/packs/<generation>-<seq>.pack` (pack ≤ `backend.maxBlobBytes`: gdrive 32 MiB, default 64 MiB) | `upload` unconditional, `list` packs, parallel per `uploadParallelism`; every sync (auto every 5 min + on world save, `:66,319-327`) |
| Manifest + head `host/HostSession.kt:399,539-562` | `<root>/manifests/<generation>.json` (tens–hundreds KB) | CAS create `writeIfMatch(path, bytes, null)`; conflict => retry next generation (up to 3); `readSmall` to read prev head; `list("<root>/manifests")` for next generation/GC |
| Join download `join/WorldDownloader.kt:38-94` (and `client/JoinFlow.kt:359`) | reads head manifest + `<root>/packs/*` | `readSmall`, `list(packs/)`, `download()` parallel (`uploadParallelism`), `PackCache` local reuse |
| Mod check `mods/ModCheck.kt:60-79`, `host/HostSession.kt:181-212` | `<root>/mods.json` (~KB) | `readSmall` + CAS `writeIfMatch` on host start and after removing mods; `prefetch` on join |
| World settings `world/WorldSettings.kt:62-72` | `<root>/settings.json` (~1 KB) | `readSmall` + `writeIfMatch(..., etag)` on settings changes / server-list ping |
| Server icon `world/ServerAppearance.kt:105-142` | `<root>/icon.png` (≤64 KiB PNG) | `upload` on change; `readSmall` on server-list display |
| Player data `cloud/CloudPlayerDataStore.kt:11-40` (Hopline hook `client/PermaLanClient.kt:459`) | `<root>/identities.json`, `skins.json`, `skins/<sha256>.png` | `readSmall`, `writeIfMatch`, `upload`, `readRange`, `list`; whenever Hopline saves/reads players |
| P2P signals `cloud/StorageSignalStore.kt:6-16`, wired `client/HostController.kt:264`, `client/JoinFlow.kt:84`, `join/JoinFlow` | `<root>/p2p/` (Hopline `SignalStore`, same paths as before) | `listQuick`, `readSmall`, `createIfAbsent` (CAS create), `delete`; tight polling loops |
| Cloud GC + history `host/CloudGc.kt:43-110,281-310` (scheduled after each upload, `HostSession.kt:593-602`) | lists `manifests/` and `packs/`, reads old manifests, deletes | `list`, `readSmall`, `delete`, `quota` (`HostSession.kt:622`); retention: `maxBackups=3`/`minBackups=2` (`HostSession.kt:69-70`), plus `history=true` hourly 48 h / daily 14 d |
| Quota / clock | — | `quota()` `client/HostController.kt:608`, `StripedBackend.quota/usage`; `serverTimeMillis()` `client/JoinPermaLanScreen.kt:558,582,734`, `host/HostSession.kt:80`, `join/HandoffElection.kt:127,219,310`, `CloudGc.kt:67` |
| World move `cloud/WorldMover.kt:55-105` | copies `worlds/<cloudId>/**` except `lease.json,moved.json,p2p/,handoff/`; writes `<root>/moved.json` (CAS) | `list`, `download`, `upload`, `readRange` verify |
| Volumes / redirect `cloud/StripedBackend.kt`, `cloud/WorldVolumes.kt:39,68`, `cloud/WorldMover.kt:24` | `<root>/volumes.json`, `<root>/moved.json` | internal to `cloud/`; `readSmall`/`writeIfMatch` |

Note: there is no cloud backup directory. "Backups" from 1.0.24 (`backup/BackupStore.kt`, `client/Backups.kt`) are local zips under `<gameDir>/permalan/backups`; cloud "history" is old manifests kept by `CloudGc` + compaction.

## 3. Backend creation & account model — `cloud/Backends.kt:11-51`, `config/PermaLanStore.kt:14-42`

```kotlin
data class CloudAccount(val id: String, val provider: String, val appKey: String, val refreshToken: String,
    val label: String, val createdAt: Long, val fromInvite: Boolean = false)            // PermaLanStore.kt:14-26
```
`accounts.json` = `{ version: 1, accounts: [CloudAccount...] }` (`PermaLanStore.kt:39-42`, file at `config/permalan/accounts.json`, `PermaLanStore.kt:46`). `appKey` is per-provider:
- `gdrive`: Drive id of the `PermaLAN` root folder (blank = find/create); `refreshToken` = Google refresh token.
- `dropbox`: app key; refresh token.
- `gscript`: Apps Script bridge URL; refresh token empty.
- `s3`: `appKey = "1|<endpoint>|<region>|<bucket>|<prefix>"`, `refreshToken = "<accessKeyId>:<secret>"` (`cloud/s3/S3Config.kt:56-68`).

Provider ids: `"dropbox"`, `"gdrive"`, `"gscript"`, `"s3"` — `Backends.create` `when` (`cloud/Backends.kt:19-28`), `InviteCodec.VALID_PROVIDERS` (`invite/Invite.kt:23`). `Backends.create(account)` caches one backend per `provider\0appKey\0refreshToken` (session lifetime; reuses HTTP/token/file-id caches). `Backends.forWorld(account, cloudId)` returns a cached `StripedBackend(create(account), cloudId, ::openVolume, onMoved=...)`; `openVolume` creates a backend for a `VolumeSpec` via `CloudAccount("volume-<id>", ...)`. `onWorldMoved` hook set by client (`client/PermaLanClient.kt:57`).

## 4. `DriveBackend` — `cloud/gdrive/DriveBackend.kt:38-828`

- Path mapping (:41-45, :137-234): one folder chain in Drive, not a single folder per world: root folder `PermaLAN` (`ROOT_NAME`, :820) in My Drive root (id = `appKey`, else `findOrCreateRoot()` :116), and `a/b/c.json` => folder `a` -> folder `b` -> file `c.json`. Oldest same-name file wins (`listByName` :236-247). Caches: `folderIds` path->id, `fileIds` normPath->file id (:85-87); 404 invalidates (:226,:249,:500). `rootId(): String` (:104).
- Auth (:58-66, :612-658): `DriveTokenSource.accessToken(forceRefresh=false)`. On 401: one `forceRefresh=true` retry; 429/5xx/I/O: backoff 0.5/1/2/4 s; `DriveAuthException` from tokens propagates untouched. `serverTimeMillis()` = local clock + skew from HTTP `Date` header (:600-603, :660-673). `quota()` = `about?fields=storageQuota` (:585-598). Limits: `maxBlobBytes = 32 MiB`, `uploadParallelism = 4` (:74-75); multipart ≤ 5 MiB, resumable chunks 8 MiB (:823-824). `upload()` creates or PATCHes existing file (:364-398).
- `writeIfMatch` (:288-362), since Drive v3 has no If-Match/ETag:
  - `expectedEtag == null`: if a file exists -> `Conflict(existing.version)`; else `createIfAbsent` (:299-328): POST with `appProperties.plw = <16-hex nonce>`, sleep `settleMs` (2000 ms, :70), list same-name files; if ours is the oldest -> `Ok(version)`, else delete ours and `Conflict(oldest.version)`.
  - `expectedEtag != null`: `findFile`, compare `existing.version == expectedEtag`, then `updateIfMatch` (:330-362): PATCH with new nonce in `appProperties.plw`, sleep settle, GET metadata; `plw == our nonce` -> `Ok(file.version)` else `Conflict(file.version)`; 404 -> `Conflict(null)`.
  - Residual race: writes slower than settle delay; lease heartbeat detects loss. Cost ~2 s per CAS write.
- `DriveTokenSource` — `cloud/gdrive/DriveTokenSource.kt:4-82`: caches one access token, refreshes 60 s before expiry (thread-safe), `lastFailure: DriveFailure?`, `replaceRefreshToken(old, new)` static mapping. Refresh goes through `DriveBroker.refresh(refreshToken)` => `POST $baseUrl/drive/refresh` `{refresh_token}` -> `{access_token, expires_in}`.

## 5. Invite `permalan1:` — `invite/Invite.kt:8-98`, `config/PermaLanStore.kt:97-119,147-153,314-326`

```kotlin
data class Invite(val provider: String, val appKey: String, val refreshToken: String, val cloudId: String, val name: String)  // Invite.kt:8-14
```
- Built: `PermaLanStore.inviteFor(levelId, worldName)` (:315-326) reads the world binding (`worlds/<safe>-<hash>.json` with `cloudId` and `accountId`) and copies that account's `provider/appKey/refreshToken` + binding `cloudId` + world name. Encoded by `InviteCodec.encode` (:34-38): `"permalan1:" + base64url(gson JSON)`. Used in `client/HostController.kt:557-558,993-994`, `client/JoinPermaLanScreen.kt:200` (display), `client/ServerListBridge.kt:231-232`.
- Parsed: `InviteCodec.decode(text)` (:51-89): prefix check, base64url, JSON, validates provider in `VALID_PROVIDERS`, non-blank appKey, non-blank refreshToken for dropbox/gdrive, `cloudId` is a canonical UUID, name truncated to 64. `trimToInvite` (:44-49), `PREFIX = "permalan1:"` (:21). Callers: `client/JoinPermaLanScreen.kt:435` (connect box), `client/ServerListBridge.kt:46,81,243,250` (server list ping/join). `InviteCodecTest` in `src/test/kotlin/dev/permalan/invite/`.
- Drive credential in the invite: `provider="gdrive"`, `appKey` = Drive id of the host's `PermaLAN` root folder, `refreshToken` = host's Google refresh token, `cloudId` = world's UUID. DECISIONS.md: every guest acts as the host's Drive app (`drive.file`), the invite carries the host's grant; no per-friend grant.
- "Scoped to one world" (no "c4" identifier in the repo; it is this mechanism): the guest never gets a new provider session. On join, `PermaLanStore.addInviteAccount(provider, appKey, refreshToken, label)` (:102-119) stores the credential as a `CloudAccount` with `fromInvite = true` (if the player already owns the same `provider+appKey`, the own account is reused), and `rememberGuestWorld(cloudId, account.id)` (:148-153) writes `guest-worlds.json` = `{ "<cloudId>": "<accountId>" }`. Scoping is enforced in the mod, not by the provider: `ownAccounts()` filters out `fromInvite` (:95), so invite accounts never appear in `ProviderScreen` (`client/setup/SetupScreens.kt:215`), never offered for new worlds/added volumes (`CloudsScreen` uses `ownAccounts()`, `ui/CloudsScreen.kt:310`), `AccountsScreen` blocks revoke of invite tokens (`ui/AccountsScreen.kt:173-175`) and marks them "from invite", and lookup is by cloud id (`accountForCloud(cloudId)` :203-204 = binding or `guest-worlds.json`). Technically the credential can reach the whole Drive root folder of the host. Join call sites: `client/JoinPermaLanScreen.kt:545-548`, `client/ServerListBridge.kt:90-97`.

## 6. Sign-in — `cloud/gdrive/DriveSignIn.kt`, `DriveBroker.kt`, `DrivePkce.kt`, `DriveProblems.kt`, `DriveRevoke.kt`

- Broker: `DriveBroker(baseUrl = defaultBaseUrl(), http, timeout)` (`DriveBroker.kt:43-47`); default `DEFAULT_URL = "https://permalan-drive-18f440813bab.herokuapp.com"` (:131); overrides `-Dpermalan.drive.broker`, `-Dpermalan.drive.client` (sent as `X-PermaLAN-Client`). OAuth client secret lives only in the broker.
- `DriveBroker.startUrl(port: Int, challenge: String): String = "$baseUrl/drive/start?port=$port&challenge=$challenge"` (:50) — the only place query params are assembled.
- `DriveBroker.claim(handoff: String, verifier: String): DriveTokens` (:53-64): `POST /drive/claim {handoff, verifier}` -> `{access_token, refresh_token, expires_in}` (refresh_token required).
- `DriveBroker.refresh(refreshToken)` (:67-75) `POST /drive/refresh`; `healthy()` (:78-87) `GET /health` == "ok"; `classify(status, code)` (:140-147) -> `DriveFailure { SIGN_IN_AGAIN, BROKER_DOWN, RATE_LIMITED, OTHER }` (:15-24). `DriveAuthException(failure, code)` (:26).
- `DriveSignIn(broker, openBrowser, portRange = 49152..65000).run(timeoutMs = 300_000, isCancelled)` (`DriveSignIn.kt:23-48`): `DrivePkce.newVerifier()` (32 B, base64url, `DrivePkce.kt:18`), `DrivePkce.challenge(verifier)` (S256, :25), `bindLoopback` (:84-105) binds `com.sun.net.httpserver.HttpServer` on IPv4 `127.0.0.1`, random port (25 attempts), context `/`; opens browser with `broker.startUrl(server.address.port, challenge)`; waits (200 ms polls) for browser redirect to `http://127.0.0.1:<port>/permalan/drive?handoff=<id>` or `?error=<code>` (`CALLBACK_PATH = "/permalan/drive"`, :171; `parseOutcome` :133-140; `failureFor` :157-162); answers a tiny HTML page; then `broker.claim(handoff, verifier)`. Private helpers: `complete`, `awaitCallback`, `handleCallback`, `bindLoopback`.
- Caller/UI: `client/setup/GoogleDriveOneClickScreen.kt:76-124` runs `DriveSignIn(openBrowser = { dev.hopline.compat.openLink(url) }).run(...)` on a daemon thread, builds `DriveBackend("", DriveTokenSource(refreshToken))`, `rootId()`, then `store.addAccount("gdrive", root, refreshToken, "Google Drive")` (:91-95). Errors mapped via `DriveProblems.failureOf(e)` (`DriveProblems.kt:17-31`). Revoke: `revokeGoogleToken(refreshToken)` (`DriveRevoke.kt`, Google OAuth revoke, used by `AccountsScreen.kt:173-185`).
- Reuse for a new "picker" sign-in that only appends extra query params to the Google auth URL: reuse `DrivePkce.newVerifier/challenge`, the `DriveSignIn` loopback/callback/claim machinery, `DriveBroker.claim`, `DriveTokenSource`, `DriveBackend`. The only hard-coded spot is `DriveBroker.startUrl(port, challenge)` (:50) — add an overload/parameter (e.g. `startUrl(port, challenge, extra: Map<String,String>)` appending `&k=urlencoded(v)`) and pass it from `DriveSignIn.run` (or a subclass/variant of `DriveSignIn` exposing the extra params alongside `openBrowser`); the broker (`/drive/start`) must forward those params to Google's auth URL (broker source is not in this repo). Callback path stays `/permalan/drive?handoff=`. Tokens still come back from `/drive/claim`.

## 7. Provider-selection UI

- Wizard card list: `ProviderScreen` in `client/setup/SetupScreens.kt:195-404`. `init()` (:213-246) lists `store.ownAccounts()` ("connected" reuse cards via `addConnectedSection`) then new-provider cards added with `addCard(widgetItems, cy) { y -> ... }`: `googleDriveOneClickCard` (:333, -> `GoogleDriveOneClickScreen`), `googleDriveCard` (:347, gscript -> `GoogleSetupScreen`), `dropboxCard` (:361, -> `DropboxSetupScreen`), `s3Card` (:375, -> `S3SetupScreen`), `oneDriveCard` (:390, disabled "coming soon").
- Card widget: `client/setup/ProviderCard.kt:21-31` — `ProviderCard(x, y, width, title, difficulty: Difficulty, timeText, pros, cons, onClick: () -> Unit)`.
- Adding a provider: (a) write a setup screen extending `StepWizardScreen` (pattern `GoogleDriveOneClickScreen.kt:23-143`) whose end calls `store.addAccount("<id>", appKey, refreshToken, label)` and `onConnected`/`store.bind(levelId, acc.id)`; (b) add a `ProviderCard` in `ProviderScreen.init`; (c) register the id in `Backends.create` (`cloud/Backends.kt:22-26`), `InviteCodec.VALID_PROVIDERS` (`invite/Invite.kt:23`), and label maps: `client/ui/AccountsScreen.kt:128-132` (`providerName`), `client/JoinPermaLanScreen.kt:950-954` (`providerLabel`), `client/ServerListBridge.kt:83-88`, `client/ui/PermaLanStatus.kt:234-238`; for "add cloud" also the three new-cloud buttons in `CloudsScreen.PickCloudScreen` (`client/ui/CloudsScreen.kt:343-357`); `AccountsScreen` connect button uses `GoogleDriveOneClickScreen` (`AccountsScreen.kt:57-66`). Lang keys live in `src/main/resources/assets/permalan/lang/`.

## 8. Pack format & compaction (1.0.25 "pack compaction")

- Manifest v2 — `sync/Model.kt:21-54`: `Manifest(formatVersion, generation, parentGeneration, createdAtMillis, files: Map<String,ItemRef>, regions: Map<String,RegionManifest>)`; `ItemRef(pack, offset, length, hash, enc: String? = null, contentHash: String? = null)`; `ChunkRef(timestamp, compressionType, external, ref: ItemRef)`; `RegionManifest(chunks: Map<Int, ChunkRef>)`; `SUPPORTED_FORMAT_VERSION = 2`; `ManifestJson` (compact Gson).
- Pack files: `sync/PackWriter.kt:8-82` writes blobs appended into `"<generation>-<seq>.pack"` in the world folder; rolls to a new pack when it would exceed `maxPackBytes` (passed `backend.maxBlobBytes`), a single oversized blob gets its own pack. A pack is a plain concatenation of blobs addressed by `(pack, offset, length)`.
- What is stored: loose files as whole-file blobs, sha256 in `hash`; if `DevFlags.compressLooseFiles()` and raw-deflate saves ≥10% (and size > 512, not `.dat/.dat_old/.mca/.gz/.zip/.png/.jpg/.ogg`), stored compressed with `enc="deflate"`, `contentHash` = sha256 of plain content, `hash` = sha256 of stored bytes (`sync/SnapshotBuilder.kt:37-62`, `sync/BlobCodec.kt`). `.mca` regions (`region/`, `entities/`, `poi/` matching `RegionCodec.parseRegionFileName`) are split per chunk (`sync/SnapshotBuilder.kt:64-94`, `sync/region/RegionCodec.kt`); each chunk blob = `[compressionType byte, external flag byte] + payload`, sha256 of that = chunk hash; `ChunkRef` stores timestamp/compressionType/external.
- Dedup: change detection/content-addressed against the *previous manifest only*: loose files skipped if `(prevRef.contentHash ?: prevRef.hash) == contentHash` (:44-45); region chunks skipped if previous chunk at same (region index) has same hash/compression/external (:73-79). Not a global CAS store: blobs within one snapshot are not deduplicated against each other, and each generation's new blobs go to new packs. Joiners dedup downloads by local pack cache (`sync/PackCache.kt`, `join/WorldDownloader.kt:64-75`); blob integrity checked by sha256 on read (`sync/BlobSource.kt:15-44`).
- Compaction: `sync/PackCompactor.kt`. `plan(manifest, packSizes, minDeadRatio=0.30, packLiveRatioMax=0.5, maxRewriteBytes=64 MiB): Plan?` (:40-92): live bytes per pack = distinct `(pack,offset,length)` refs summed; triggers if dead ≥ max(1 MiB, 30% of referenced pack sizes); candidates are packs not prefixed `"<generation>-"` with live/size < 0.5, lowest ratio first, while live bytes ≤ 64 MiB. `apply(manifest, plan, source, writer): Manifest` (:96-125) copies live blobs once per `(pack,offset,length)` into `PackWriter(generation, outgoingDir, backend.maxBlobBytes, firstSeq = 1000)` (new packs `<generation>-1000+.pack`, `host/HostSession.kt:442-475`), remaps refs. Then all packs are uploaded before manifest CAS; head commit; GC.
- Cloud GC/history: `host/CloudGc.kt:19-110` keeps newest `keep` manifests (`HostSession.kt:622` chooses 3 or 2 by quota), never deletes manifests younger than 2 h or the one before head, deletes only packs referenced by deleted manifests and not by kept ones; `history=true` keeps newest per hour for 48 h and per UTC day for 14 d.
- Above the backend the sync layer therefore does: region-chunk splitting, per-chunk sha256 dedup vs previous manifest, optional loose-file deflate, pack rollover at `maxBlobBytes`, pack compaction, and pack spreading via `StripedBackend` (only `packs/` paths are striped across `volumes.json` clouds).

## 9. Tests

- Cloud tests: `src/test/kotlin/dev/permalan/cloud/` — `LocalFolderBackendTest`, `StripedBackendTest`, `HttpRetryTest`, `WorldMoverTest`, `WorldVolumesTest`; subpackages `cloud/gdrive/` (`DriveBackendTest`, `DriveBrokerTest`, `DriveSignInTest`, `DrivePkceTest`, `DriveProblemsTest`, `DriveRevokeTest`, `DriveTokenSourceTest`, fakes `FakeDriveServer`, `FakeDriveBroker`), `cloud/s3/` (`S3BackendTest`, `S3ConfigTest`, `SigV4Test`, `S3LiveTest`), `cloud/dropbox/` (`DropboxBackendTest`, `FakeDropboxServer`, `DropboxLiveTest`), `cloud/gscript/` (`GoogleScriptBackendTest`, `GoogleScriptLiveTest`). Related: `test/kotlin/dev/permalan/invite/InviteCodecTest`, `host/CloudGcTest`, `lease/LeaseManagerTest`, `sync/*`.
- Live tests are skipped unless env vars are set: `PERMALAN_S3_ENDPOINT/REGION/BUCKET/ACCESS_KEY/SECRET_KEY` (`S3LiveTest`), `PERMALAN_DROPBOX_APP_KEY`, `PERMALAN_GSCRIPT_URL`, and Hopline relay `HOPLINE_LIVE_RELAY=1` (`build.fabric.gradle.kts:77-79`). JUnit 5 (`useJUnitPlatform()`, `build.fabric.gradle.kts:46-48,77-79`).
- Stonecutter (`settings.gradle.kts:24-43`): subprojects are `versions/<mc>-<loader>` named `<mc>-<loader>`: `1.20.1-fabric`, `1.21.1-fabric`, `1.21.1-neoforge`, `1.21.11-fabric/neoforge`, `26.1.2-*`, `26.2-*`, `26.3-*`, `26.4.1-fabric`; `vcsVersion = "1.21.1-fabric"`; `stonecutter.gradle.kts:9` active `1.21.1-fabric`. CI runs `./gradlew ":<project>:build"` (`.github/workflows/build.yml:14-28,58`).
- Command for cloud tests on one combo (not run here):
  `./gradlew :1.21.1-fabric:test --tests "dev.permalan.cloud.*"` (other combos: replace project, e.g. `:26.3-neoforge:test`; single class `--tests "dev.permalan.cloud.gdrive.DriveBackendTest"`).
