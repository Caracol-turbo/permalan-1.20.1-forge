# Design: provider `gboxes` (Google Drive, Picker + fixed boxes)

Goal: each friend uses THEIR OWN Google account with `drive.file`, granted per file through the
desktop Google Picker, on a fixed set of files ("boxes") that the creator pre-creates. No token in
invites, per-friend revoke = unshare the folder, all data stays in the creator's quota.

Key idea: keep ALL of PermaLAN's sync layer (manifests, packs, compaction, GC, lease, handoff,
signals) unchanged. `gboxes` is just a new `StorageBackend` that emulates a path filesystem on top
of a fixed pool of Drive files, so no virtual path ever needs a NEW Drive file.

## Drive layout (created once by the creator, all files owned by the creator)

Folder `PermaLAN boxes - <world name>` (any name; we only use ids). Inside:
- `index`   : tiny JSON, link-shared `anyone:reader`. `{ "v":1, "dir": "<dirId>", "boxes": ["<id>", ...] }`.
              A friend can read it ANONYMOUSLY (drive.usercontent.google.com/download?id=..&export=download)
              before having any grant, to learn the ids to put in the Picker.
- `dir`     : the directory, JSON. CAS-protected (DriveFiles.casById).
- `box-000` .. `box-127`: POOL = 128 generic files.

`dir` JSON:
```
{ "v":1, "files": { "<virtual path>": { "box": "<boxId>", "size": n } }, "quota": {"total":n,"used":n,"t":ms} }
```
A box id not referenced by `files` is free. Box content = the virtual file's bytes (whole file).

## Virtual file semantics (StorageBackend over the pool)
- etag of a virtual file = `"<boxId>:<driveVersion>"` of its box.
- `readSmall(path)`: dir lookup (cached dir; on miss re-read dir) -> GET box content + version.
- `writeIfMatch(path, bytes, expected)`:
  - expected != null: mapping must exist and box id must equal expected's box id; then `casById(box, bytes, expectedVersion)` -> Ok("box:newVersion") / Conflict(current etag).
    (No dir write: fixed files like lease.json, settings.json never touch dir after creation.)
  - expected == null (create-if-absent): `allocate(path, bytes)` (below). If the path already exists -> Conflict(current etag).
- `upload(path, file)`: if mapped -> overwrite box content (resumable for > 5 MiB). Else allocate.
- `delete(path)`: dir CAS removing the mapping; then overwrite the box with 0 bytes (best effort, frees quota).
- `list(prefix)`: from a FRESH dir read: entries whose path starts with prefix (size from dir, etag "box:?" is fine? -> use "box:" + cached version or "").
- `readRange/download`: GET box with Range / streamed to file.
- `quota()`: from `dir.quota` (creator refreshes it with its own about.storageQuota whenever it writes dir; friends cannot see the creator's quota). If absent, return Quota(Long.MAX/2, 0).
- `serverTimeMillis()`: same as DriveBackend (HTTP Date skew).
- `maxBlobBytes = 256 MiB` (fewer, bigger packs -> fewer boxes), `uploadParallelism = 2`.

### allocate(path, bytes) — two-phase so two writers never share a box
1. Read dir (fresh). If path exists -> Conflict(etag). Pick a RANDOM free box id (not in files, not in local "recently freed" set).
2. dir CAS: add `files[path] = {box, size:-1}` (reserved). Conflict -> go to 1 (max 8 tries, small random sleep).
3. Write content to the box (overwrite, unconditional — the box is ours now).
4. dir CAS: set size = bytes.size. (Readers treat size -1 as "not yet visible": readSmall/list skip it.)
   If step 4 conflicts, re-read and retry step 4 only (mapping is ours).
5. Return Ok("box:version").
Pool exhausted -> IOException("gboxes: world storage is full (128 boxes)").

Readers that see a reserved (-1) entry treat it as absent. A writer that dies between 2 and 4 leaves a
reserved entry: entries reserved for > 10 min (store reservedAt ms in the entry) are treated as free by allocate.

## CAS on one Drive file by id (DriveFiles.casById)
Same trick as DriveBackend.updateIfMatch: GET metadata (version, appProperties.plw); if version != expected -> Conflict;
PATCH upload media with new content AND metadata appProperties.plw = new nonce (multipart PATCH), sleep settle (2 s),
GET metadata: plw == ours -> Ok(version) else Conflict(version).

## Accounts / invites
- Account: `CloudAccount(provider="gboxes", appKey="<indexId>", refreshToken=<THIS player's own Google refresh token>, label="Google Drive (mundo compartido)")`.
  Creator and friends each have their own token. `fromInvite` stays false for the friend's own token
  (it is theirs), but the account is world-scoped by nature.
- Invite: provider "gboxes", appKey = indexId, refreshToken = "" (NO token), cloudId, name. `InviteCodec` must accept blank refreshToken for gboxes.
- Joining with a gboxes invite: fetch `index` anonymously -> run Picker sign-in with file_ids = [dir] + boxes ->
  check `can read` on dir + all boxes -> store account -> rememberGuestWorld(cloudId, account.id).
  If some ids are missing: tell the player "Faltan N archivos: pulsa Ctrl+A antes de Insertar" and offer retry.

## Picker sign-in
`DriveSignIn` currently opens `broker.startUrl(port, challenge)`. For the picker the MOD fetches that URL
without following redirects, takes the `Location` (Google auth URL) and appends
`&trigger_onepick=true&allow_multiple=true&file_ids=<comma ids>`, then opens THAT url in the browser.
Callback and /drive/claim stay exactly the same. (Verified by hand on 2026-12-20 with our broker and web client.)

## Creator side
- "Activate PermaLAN" with provider gboxes: sign in normally (no picker) -> create folder, 128 boxes, dir, index (set index anyone:reader) -> account appKey = indexId.
- New UI action "Compartir con un amigo (correo)": `share(folderId, email, writer)`. Also "Quitar acceso" per email (list permissions of the folder).
  The folder id is stored in index ("folder") so any member with a token could list permissions; only the creator manages them in this prototype.

## Out of scope for the first prototype
Volumes/striping, WorldMover, growing the pool, history=true (force history off for gboxes; keep 2-3 manifests).
