# PermaLAN decisions

Build conventions are shared with Hopline; see Hopline's DECISIONS.md.

PermaLAN-specific points:

- **Hopline is a separate repo and Maven artifact**, bundled jar-in-jar (Fabric include / NeoForge jarJar) and declared as a required dependency: `hopline >=1.0.0` on Fabric, `[1.0.0,2)` on NeoForge. Locally: `./gradlew publishToMavenLocal` in a Hopline checkout (JDK 25), or pass `-Phopline.repo=<maven url or path>` to PermaLAN's build; the Hopline version is pinned in `gradle/libs.versions.toml`. CI checks out the matching Hopline tag and publishes it to Maven Local. A composite build was rejected: Loom remapping of included builds is fragile.
- **No data format change:** lease JSON `Transport` is now a typealias of Hopline's class with the same field names; cloud signaling goes through `StorageSignalStore` with the same paths `worlds/<cloudId>/p2p/`, keys and ntfy topics (room id = cloud id).
- **Invite schemes:** `permalan1:` is registered as a Hopline invite scheme; Hopline's "Invite friends" button is hidden on permanent worlds, and PermaLAN skips its "make permanent?" prompt when Hopline opened the world to LAN for an invite.
- **No cross-repo churn:** PermaLAN keeps its own Compat.kt and utils.
- **Mod check:** `hopline` is ignored by the host/guest mod check (client-side, bundled).
- **Loom stays on 1.19:** 1.20 changes mixin remapping and needs in-game testing first.
- **Kotlin:** unchanged (user decision).
