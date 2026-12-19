# Hopline 1.0.0 / PermaLAN 1.3.0 — In-Game Test Plan

Never share real invite codes, tokens or IPs: this plan uses placeholders like `<hop1 code>` and `<permalan1 code>`.
Sections 2 and 3 can be tested in parallel on different instances; section 4 needs a kept 1.2.1 jar.

## 1. Setup

### Jars
- [ ] Build Hopline standalone: jar at `hopline/versions/<version>/build/libs/hopline-<v>.jar` (mod id `hopline`, version 1.0.0).
- [ ] Build PermaLAN: jar at `mod/versions/<version>/build/libs/permalan-<v>.jar` (version 1.3.0).
- [ ] The PermaLAN jar does NOT contain Hopline: no `META-INF/jars/hopline*` (Fabric) or `META-INF/jarjar/hopline*` (NeoForge).

### Machines
- [ ] PC A: host. Two options across tests: (a) same-LAN machine, (b) a second network.
- [ ] PC B: guest on a different network (home vs phone hotspot / other house).
- [ ] PC C: guest on the same LAN as the host (can be a second instance on PC A if needed).

### Minimum matrix (full pass)
- [ ] 1.20.1 Fabric (needs Fabric API + Fabric Language Kotlin)
- [ ] 1.21.1 Fabric (needs Fabric API + Fabric Language Kotlin)
- [ ] 1.21.1 NeoForge (needs Kotlin for Forge)
- [ ] 26.4.1 Fabric

### Notes for setup
- [ ] For each matrix row, confirm the required companion mods (Fabric API, Fabric Language Kotlin, or Kotlin for Forge) are installed before judging a Hopline failure as a Hopline bug.
- [ ] Keep one fresh profile/install per combo so a broken `latest.log` from a previous combo is not reused.

### Smoke test (load mod list + one LAN join only)
- [ ] 1.21.11 Fabric, 1.21.11 NeoForge, 26.1.2 Fabric, 26.1.2 NeoForge, 26.2 Fabric, 26.2 NeoForge, 26.3 Fabric, 26.3 NeoForge

## 2. Hopline alone (no PermaLAN installed)

### Load and entry points
- [ ] Launch with only the Hopline jar: Mods list shows "Hopline 1.0.0"; game reaches title screen without errors.
- [ ] `latest.log` has NO "Removed resource pack hopline from options because it is no longer compatible" line, and Options → Resource Packs does not mark Hopline's pack as incompatible.
- [ ] Open a singleplayer world: pause menu shows the "Invite friends" button top-left.
- [ ] Load into a multiplayer server (client side): pause menu shows NO "Invite friends" button.

### Invite screen
- [ ] Press "Invite friends" (or run `/hopline invite` in a non-LAN world): the world opens to LAN automatically and the Invite friends screen appears.
- [ ] Screen shows an invite code starting with `hop1:` (masked with stars by default) and status lines: "Same network", "Router UPnP", "Internet P2P-relay".
- [ ] On a LAN-only network, the "Same network" line shows OK; "Internet P2P-relay" may show unavailable/not ready.
- [ ] With UPnP working, "Router UPnP" line shows OK.
- [ ] Click Copy: code goes to the clipboard; screen shows a copied indicator.
- [ ] Show/Hide button toggles between stars and the real code on screen.

### Pasting the invite (guest client)
- [ ] Direct Connection: paste `<hop1 code>` into Server Address; field shows masked/stars; Show/Hide toggles it.
- [ ] Paste `<hop1 code>` after leftover text in the field (e.g. select-all then paste): the field keeps only the invite code.
- [ ] Add Server: paste `<hop1 code>`; the server entry name becomes the host's world name automatically.
- [ ] Add Server: pressing Done (click, and separately the Enter key) only saves the entry and returns to the list; NO join starts (no "Join:" / "Connecting to" log lines). If a join still starts, copy the log line "Hopline: join requested for an invite entry from ..." or "ignored a join that arrived right after Add/Edit Server" into the report.
- [ ] Add Server entry with `<hop1 code>`: server list shows the Hopline MOTD (world/room info), not "Can't connect to server".
- [ ] Delete the server list entry: entry disappears; no crash, no stale state.

### Joining
- [ ] Join from PC C on the same LAN via the invite (Direct Connection): connects; transport in log is direct/LAN.
- [ ] Join from PC B on a different network: connects; transport is UPnP or P2P/relay (check log line).
- [ ] Host a network with UPnP disabled on the router, join from PC B: connects via P2P/relay.
- [ ] Guest (PC B) with `-Dhopline.p2p.relayOnly=true`: the join succeeds using the relay only.
- [ ] Guest (PC B) with `-Dhopline.transports=p2p`: LAN/UPnP paths are not tried; the guest still connects. (The host-side filter is `-Dhopline.host.transports=...`.)
- [ ] Host restarts the world (same world folder): the same invite still works on the guest (room id stored in `<world>/hopline.json`).
- [ ] Host restarts the world after moving to a different network: record whether the old invite still works (the room id is the same; transports differ).
- [ ] Host has left the world / game closed: guest gets a clear "Could not reach..." message with a Back button (no raw stack trace, no hang).
- [ ] Guest presses Cancel/Back while "Connecting...": connection attempt stops cleanly; guest can start a new join immediately; host world unaffected.
- [ ] Guest presses Cancel while connecting through the relay (host on another network): same clean cancel; host sees the guest leave or no half-open guest.
- [ ] Guest immediately joins again after a cancelled attempt: the second join succeeds without restarting the game.

### Non-premium players, passwords and skins (Hopline alone)
- [ ] Two non-premium (offline) accounts: the guest joins a Hopline world with no "Invalid session" error (the invite screen's "Non-premium friends" toggle is ON by default).
- [ ] Turn "Non-premium friends" OFF on the invite screen: a non-premium guest is refused with a clear message; a premium guest still joins. Turn it back ON.
- [ ] The same non-premium guest leaves and rejoins: same inventory and position (stable identity; `<world>/hopline/identities.json` exists on the host).
- [ ] Save and Quit, reopen the same world, press Invite friends: the toggle still reads "allowed" and a non-premium guest still joins (no "Invalid session").
- [ ] A premium guest keeps their real UUID (their inventory from earlier vanilla LAN sessions in this world is kept).
- [ ] Passwords: Hopline alone has no password toggle (off), so no password prompt appears. (Passwords are tested in section 3 through PermaLAN's world settings: a non-premium guest sets a password on first join, is asked for it on the next join, and a wrong one is refused with a clear message; guest keys live in `<gameDir>/hopline/keys`, an existing `<gameDir>/permalan/keys` is migrated.)
- [ ] Skins: a premium guest shows their skin to the host and the host's skin to the guest; a non-premium guest gets an automatic skin for a premium name or can set one with `/skin`; skins persist after rejoin (`<world>/hopline/skins.json`).

### In-game
- [ ] Host runs `/ping`: shows the host's own line ("host, playing on their own PC"); a guest running `/ping` sees their own latency.
- [ ] Host runs `/ping <player>`: shows that player's ping.
- [ ] Host runs `/ping all`: shows ping for everyone.
- [ ] `/ping all` with exactly one player connected says "Ping of the connected player:" (singular), with two or more the plural header.
- [ ] Guest runs `/ping`, `/ping <player>`, `/ping all`: same commands work for the guest.
- [ ] (If Simple Voice Chat installed on both) Host and P2P guest can hear each other; voice flows through the P2P tunnel.
- [ ] (If a conflicting LAN mod is installed, e.g. Essential/Open to LAN mod) Hopline shows a warning about conflicting LAN mods when opening to LAN; hosting still works (or the warning explains what to disable).
- [ ] Guest leaves the world: log shows the tunnel closed (or a fresh reconnect from the same guest succeeds right after).
- [ ] Host leaves the world while a guest is connected: the guest is disconnected with a clear message (not a freeze); tunnel on both sides closes.
- [ ] Open the host's `latest.log`: no invite code, token or IP printed in plain text (invite codes only appear masked/starred).
- [ ] Specifically: the guest's leave/kick line during login looks like `Name (/100.64.x.x:port) lost connection` (masked) or has no address; LAN guests show `lan`; no full public or Tailscale address anywhere in the host log.
- [ ] Relay choice from Europe: the log line `Relay latency: euc1 N ms, use1 N ms, ...` is present and the chosen home relay is euc1 (EU) unless another relay is clearly faster (more than max(15 ms, 15 %)). Report the line.
- [ ] Open the guest's `latest.log`: same check — no code, token or IP in plain text.

## 3. PermaLAN + Hopline (both jars installed)

- [ ] Launch with PermaLAN 1.3.0 + Hopline 1.0.0 (+ Kotlin): Mods list shows both.
- [ ] Launch with PermaLAN alone (no Hopline jar): the loader shows its missing-dependency screen naming hopline (Fabric: >=1.0.0; NeoForge: [1.0.0,2)); no crash report.
- [ ] With an older Hopline than required (if available) the loader shows the version-mismatch screen; with a newer 1.x Hopline the game loads normally.
- [ ] Check the log: exactly one Hopline instance initializes (no doubled `[Hopline` init blocks).
- [ ] Open a permanent world: pause menu shows NO Hopline "Invite friends" button; PermaLAN's status button is present in its place.
- [ ] In the permanent world: PermaLAN features work as in 1.2.1 — hosting to cloud, lease/handoff, backups, world settings, password, skins.
- [ ] Permanent world created with 1.2.1: identities, passwords and skins saved in the cloud (`worlds/<cloudId>/identities.json`, `skins.json`) still apply — a non-premium guest keeps their inventory and skin, and their saved password still works (no new password prompt).
- [ ] PermaLAN world settings "online mode" / passwords / skins toggles still take effect (now applied through Hopline).
- [ ] Open a non-permanent world: Hopline "Invite friends" button IS shown.
- [ ] Use "Invite friends" on the non-permanent world: world opens to LAN, invite works end to end, and PermaLAN does NOT show its "make this world permanent?" prompt.
- [ ] Open the same non-permanent world with vanilla's "Open to LAN" button instead: PermaLAN DOES show its permanent-world prompt as before.
- [ ] Guest pastes a `<permalan1 code>` in Direct Connection: PermaLAN's join screen opens (not Hopline's).
- [ ] Server list entry with `<permalan1 code>`: keeps its PermaLAN behavior and shows lease status in the entry.
- [ ] In the same client, a `<hop1 code>` invite also works: Direct Connection / Add Server accept it and join the Hopline-hosted world.
- [ ] `hop1:` invites work from the guest even while the host's world is permanent — only via Hopline's own path (button hidden on host), so instead: host runs `/hopline invite` in a permanent world and the guest joins with `<hop1 code>` (record result if this is unsupported).
- [ ] In a non-permanent world, host runs `/hopline invite` twice in a row: the second invocation reuses the same code (no new room id) and does not duplicate the LAN open.
- [ ] While hosting to guests via Hopline, open PermaLAN's world settings and change a setting: the change applies without dropping the active guests (record result).

## 4. Backward compatibility with 1.2.1

- [ ] A `<permalan1 code>` invite created by PermaLAN 1.2.1 joins a world hosted by PermaLAN 1.3.0 (host has PermaLAN 1.3.0 + Hopline 1.0.0): join succeeds.
- [ ] Existing cloud world on Dropbox: opened by a 1.2.1 host, joined by a 1.3.0 guest; sync works.
- [ ] Same, reversed: 1.3.0 host, 1.2.1 guest: sync works (if the mod/version check refuses mixed versions, record the exact refusal message and which side shows it).
- [ ] Existing cloud world on Google Drive Apps Script bridge: open + handoff between 1.2.1 and 1.3.0 works (record result).
- [ ] Existing cloud world on S3/R2: open + handoff between 1.2.1 and 1.3.0 works (record result).
- [ ] Lease/handoff from a 1.2.1 host to a 1.3.0 guest completes; the guest becomes host and the world keeps syncing.
- [ ] Existing server list entries with `<permalan1 code>` after upgrading to 1.3.0: names and icons are kept, entries still work.
- [ ] P2P join between a 1.2.1 client and a 1.3.0 client (signaling paths and ntfy topics unchanged): connection establishes; record which transports were used.
- [ ] Join request via relay + ntfy between 1.2.1 and 1.3.0: the host receives the join request notification and can accept it (record result if notifications differ between versions).
- [ ] Dev property rename: `-Dhopline.transports=...` / `-Dhopline.relays=...` / `-Dhopline.relay.token=...` are honored; the old `permalan.*` names have no effect (record if a fallback exists).

## 5. What to collect on failure

Redact codes, tokens and IPs before sharing any collected log.
- [ ] `latest.log` lines starting with `[Hopline` and `[PermaLAN` (copy the last ~50 lines; redact any code/token/IP).
- [ ] The transport used (direct LAN / UPnP / P2P relay) from the log's transport line.
- [ ] Minecraft version and loader (e.g. 1.21.1 Fabric, 26.3 NeoForge).
- [ ] Which jars were installed, and the exact jar filenames used.
- [ ] A screenshot of the invite screen status lines or the error message shown to the player.
- [ ] For join failures: the guest side AND the host side logs (both sides often hold the missing half of the story).
- [ ] For matrix rows where the smoke test failed: the exact step that failed first (mod load, invite screen, paste, join, or in-game feature).
- [ ] The Hopline jar filename and PermaLAN jar filename in use, so the failure maps to an exact build.
- [ ] Whether the failure is reproducible on a retry, or happened only once (helps separate relay flakiness from real bugs).

## 6. PermaLAN 1.3.0: Google Drive (one click)

Use a Google account with free space; a second player on another PC for the friend checks.

- [ ] **Wizard order:** open a singleplayer world → `/permalan enable` (or Open to LAN → make permanent). The
      first provider card is "Google Drive (recommended, one click)", the second "Google Drive (advanced,
      Apps Script, no server)". Texts correct in English and Spanish.
- [ ] **Sign-in:** choose the one-click card → "Sign in with Google" → the browser opens Google's consent
      for PermaLAN with access only to files it creates → allow → the browser shows "Google Drive connected"
      and the game continues to Done. A folder `PermaLAN` appears in My Drive root with `worlds/<id>/`.
- [ ] **Cancel / deny:** start again and press Cancel in game → back without an account; deny consent in the
      browser → message "Sign-in was cancelled or permission not granted".
- [ ] **Host:** the world uploads, the status screen shows Google Drive, hosting works, `latest.log` has no
      token, verifier or handoff id (search for `ya29.` and `1//`).
- [ ] **Friend joins:** copy the `permalan1:` invite → friend pastes it in Direct Connection → joins (direct
      or P2P). Handoff: host leaves → friend becomes host → original host rejoins as guest.
- [ ] **Concurrent takeover:** host quits; two friends open the world within a second of each other → only
      one hosts, the other joins it (or sees the lease-lost screen and rejoins). No world corruption.
- [ ] **Big world:** a world with packs > 5 MB uploads (resumable upload) and downloads on the friend's PC.
- [ ] **Restart:** close the game, reopen, open the world from Multiplayer → it refreshes the token silently.
- [ ] **Broker down:** start the game with `-Dpermalan.drive.broker=http://127.0.0.1:1` (after the access
      token expired, ~1 h, or on a fresh launch) → opening/joining the world shows "PermaLAN's Google Drive
      sign-in service is not responding" with Try again / Switch to Apps Script (guide) / Back; the server list
      MOTD says the service is not responding; `latest.log` has a WARN line. Try again keeps the screen while
      down; relaunch without the flag → Try again works.
- [ ] **Revoked access:** remove PermaLAN in myaccount.google.com → Security → Third-party access → opening
      the world says Google Drive access was removed (sign in again), not "service down".
- [ ] **Migration:** with the broker flag still set, choose "Switch to Apps Script (guide)" → follow the steps
      with the SAME Google account → after connecting, the world opens through the script with all its data
      (no copy, same `PermaLAN` folder). The new invite (provider Apps Script) works for a friend; the old
      `gdrive` invite no longer does.
- [ ] **1.2.1 clients:** a 1.2.1 player pasting a `gdrive` invite gets "not a valid invite" (expected).

## 7. Update check

Serve a fake release JSON locally so no real GitHub call is made:

```sh
mkdir -p /tmp/fake/repos/Gnevoo/permalan/releases /tmp/fake/repos/Gnevoo/hopline/releases
echo '{"tag_name":"v9.9.9","html_url":"https://github.com/Gnevoo/permalan/releases","name":"PermaLAN 9.9.9","draft":false,"prerelease":false}' > /tmp/fake/repos/Gnevoo/permalan/releases/latest
echo '{"tag_name":"v9.9.9","html_url":"https://github.com/Gnevoo/hopline/releases","name":"Hopline 9.9.9","draft":false,"prerelease":false}' > /tmp/fake/repos/Gnevoo/hopline/releases/latest
python3 -m http.server 8765 --directory /tmp/fake
```

Delete `<gameDir>/hopline/update-check.json` first, then launch the game with `-Dhopline.updateCheck.apiBase=http://127.0.0.1:8765`.

- [ ] **Notice:** StatusScreen shows "Update available: PermaLAN 9.9.9 (you have 1.3.0)" first and "Update available: Hopline 9.9.9 (you have <version>)" second, each with What's new, Modrinth page and Ignore this version; readable at 854x480, GUI scale 2.
- [ ] **World settings:** WorldSettingsScreen shows the one-line notice(s) in the footer above the buttons, and a listener refresh works if the screen is already open when the check finishes.
- [ ] **Hopline invite screen:** the Hopline notice appears at the top of Hopline's invite screen.
- [ ] **What's new:** opens the browser at the release URL (`https://github.com/Gnevoo/permalan/releases` and Hopline's).
- [ ] **Modrinth page:** opens `https://modrinth.com/mod/permalan` (or `hopline`) in the browser.
- [ ] **Ignore this version:** hides that update at once; after a game restart it is still hidden (the version is in `dismissed` in `update-check.json`). A different newer version would show again.
- [ ] **24 h cache:** a second launch within 24 h makes no request to the fake server (its log shows none) and logs "Hopline: update check skipped (cached)"; the notice still appears.
- [ ] **System property off:** launch with `-Dhopline.updateCheck=false` → no request (server log shows none), no notice, log line "Hopline: update check skipped (disabled)".
- [ ] **Settings switch off:** World Settings → Cloud → "Check for updates: On" → click it → becomes "Check for updates: Off" (note: applies to all worlds); relaunch → still off, no request, no notice, log line "Hopline: update check skipped (disabled)". Turning it back on runs the check on the next launch.
- [ ] **Offline / server down:** stop the fake server (or use `http://127.0.0.1:1`) → no notice, exactly one INFO line "Hopline: update check skipped (offline-or-failed)", no error or stack trace in `latest.log`.

## 8. Upgrade from 1.2.x

Everything 1.2.x saved is kept and read in place by 1.3.0. The old `permalan/` folder must stay
(guest passwords are copied to `hopline/keys` on first launch, never moved).

Prepare once, on PermaLAN 1.2.1 (no Hopline jar yet), on the host PC:

1. Create a world and make it permanent in a cloud account (any provider; use test accounts).
2. Turn on "Guest password" in the world settings and set a password.
3. Play in that world once with a non-premium guest (the guest sets their own name/identity normally).
4. Paste a `permalan1:` invite for the world into the server list on both the host and the guest PC
   (Direct Connection / server list entry).
5. Make a local backup of the world (or replace/restart the world once so a `-anterior-` backup exists).
6. Quit the game on all PCs.

Then replace the jars on all PCs with PermaLAN 1.3.0 + Hopline 1.0.0 (plus the Kotlin mod for the
loader) and launch the host once.

- [ ] **Migration log:** on the first 1.3.0 launch, `latest.log` has exactly one INFO line
      "Hopline: migrated N saved password file(s) from PermaLAN 1.2" (N >= 1 if any cloud world had a
      password); `<gameDir>/hopline/keys/` now contains the key file(s) and the originals are still in
      `permalan/keys/`. A second launch logs nothing (idempotent).
- [ ] **World still permanent and bound:** the world opens through the same cloud account, the server
      list entry appears on its own, and the world's identity/bindings are unchanged (no re-registration
      of the cloud world).
- [ ] **Backups listed:** the backup screen lists the 1.2.x backup with its world name, date and
      "keep" flag; retention days are the ones saved in 1.2.x.
- [ ] **Invite entry joins:** the old `permalan1:` server list entry still joins the cloud world
      (Direct Connection too), on host and guest.
- [ ] **Guest password without a prompt:** the non-premium guest (or any guest who had saved the
      password in 1.2.x) joins with the saved password, no password prompt.
- [ ] **Non-premium guest keeps inventory/skin:** the same guest still has their inventory and skin
      from the 1.2.x sessions.
- [ ] **World settings unchanged:** world settings (difficulty, game mode, PvP, whitelist, MOTD,
      passwords on, skins flags) are exactly what 1.2.x had.

### Mixed versions

While the group is updating, mixed versions must keep working over the EU relays / P2P (n0). These
checks run before every PC has updated:

- [ ] **1.2.1 guest → 1.3.0 host:** over P2P and over an EU relay, the 1.2.1 guest joins the 1.3.0
      host's world (chat, movement, sync).
- [ ] **1.3.0 guest → 1.2.1 host:** over P2P and over an EU relay, the 1.3.0 guest joins the 1.2.1
      host's world.
- [ ] **1.2.1 invites in 1.3.0:** a `permalan1:` invite generated by 1.2.1 decodes and joins in 1.3.0
      (and a 1.3.0 `permalan1:` invite joins in 1.2.1).
- [ ] **Handoff between versions:** start a session with a 1.2.1 host, quit and resume with the 1.3.0
      host (and the other way): the handoff completes and the world keeps its data.
- [ ] **US relay limit:** if the 1.3.0 host's home relay is the US Heroku relay, a 1.2.1 guest cannot
      use the relay path (expected: they connect only over P2P); the EU relays work for both versions.
