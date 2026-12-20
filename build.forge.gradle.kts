import dev.kikugie.stonecutter.controller.task.StonecutterTaskMutexService

plugins {
    // Legacy Forge (MC 1.17-1.20.1): develops against Mojang mappings and reobfuscates the jar to SRG
    id("net.neoforged.moddev.legacyforge")
    kotlin("jvm")
    kotlin("plugin.serialization")
    id("me.modmuss50.mod-publish-plugin")
}

version = sc.properties["mod.version"]
base.archivesName = "${sc.properties["mod.id"]}-forge-${sc.current.version}"

// Forge 1.20.1 runs on Java 17.
val requiredJava: JavaVersion = JavaVersion.VERSION_17

// The other loader's entrypoints don't compile here.
sourceSets.main {
    java.exclude("dev/permalan/fabric/**")
    java.exclude("dev/permalan/neoforge/**")
}

repositories {
    maven("https://thedarkcolour.github.io/KotlinForForge/") { name = "KotlinForForge" }
}

dependencies {
    // KFF provides the Kotlin runtime at runtime (4.13.0 bundles exactly the Kotlin this project compiles with).
    modImplementation("thedarkcolour:kotlinforforge:${sc.properties["deps.kff"]}")

    // Forge 1.20.1 runs mixins on SRG names: the annotation processor writes the refmap (mojmap -> SRG)
    // that the `mixin` extension below wires into compilation and the jar.
    annotationProcessor("org.spongepowered:mixin:0.8.5:processor")

    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5:${sc.properties["deps.kotlin"]}")
}

legacyForge {
    version = sc.properties["deps.forge"]

    mods {
        register(sc.properties["mod.id"]) {
            sourceSet(sourceSets.main.get())
        }
    }

    runs {
        register("client") {
            gameDirectory = rootProject.file("run")
            client()
        }
    }
}

// The tests use Minecraft/Netty classes (e.g. payload codecs).
legacyForge.addModdingDependenciesTo(sourceSets.test.get())

// Forge 1.20.1: the shared mixin config has no refmap (Fabric and NeoForge need none); here the
// annotation processor writes permalan.refmap.json and the jar carries it (see processResources,
// which points the config at it).
mixin {
    add(sourceSets.main.get(), "${sc.properties["mod.id"]}.refmap.json")
    config("${sc.properties["mod.id"]}.mixins.json")
}

java {
    withSourcesJar()
    targetCompatibility = requiredJava
    sourceCompatibility = requiredJava
    toolchain {
        languageVersion = JavaLanguageVersion.of(requiredJava.majorVersion)
    }
}

kotlin {
    jvmToolchain(requiredJava.majorVersion.toInt())
}

tasks {
    test {
        useJUnitPlatform()
        // Unit tests never reach the public relays; RelayLiveTest builds its clients itself and
        // only runs with PERMALAN_LIVE_RELAY=1.
        systemProperty("permalan.relays", "off")
    }

    processResources {
        val props = mapOf(
            "mod_id" to sc.properties["mod.id"],
            "mod_name" to sc.properties["mod.name"],
            "version" to sc.properties["mod.version"],
            "description" to sc.properties["mod.description"],
            "mod_author" to sc.properties["mod.author"],
            "license" to sc.properties["mod.license"],
            "minecraft_version_range" to sc.properties["mod.mc_compat"],
            "mixin_java" to "JAVA_${requiredJava.majorVersion}",
        )
        inputs.properties(props)
        filesMatching(listOf("META-INF/mods.toml", "permalan.mixins.json", "pack.mcmeta")) { expand(props) }
        // SRG at runtime: point the shared mixin config at the refmap the annotation processor writes.
        filesMatching("permalan.mixins.json") {
            filter { line ->
                line.replace(
                    "\"required\": true,",
                    "\"required\": true,\n  \"refmap\": \"${sc.properties["mod.id"]}.refmap.json\",",
                )
            }
        }
        exclude("fabric.mod.json", "permalan.fabric.mixins.json", "META-INF/neoforge.mods.toml", "permalan.neoforge.mixins.json")
    }

    // Forge discovers the mixin config through the jar manifest; the reobfuscated jar copies it.
    jar {
        manifest.attributes["MixinConfigs"] = "${sc.properties["mod.id"]}.mixins.json"
    }

    named("createMinecraftArtifacts") {
        dependsOn("stonecutterGenerate")
        usesService(StonecutterTaskMutexService.create(gradle, name))
    }

    withType<Jar> {
        from(rootProject.file("LICENSE")) { rename { "${it}_PermaLAN" } }
    }

    // The `jar` task produces the dev (mojmap) jar into build/devlibs; `reobfJar` produces the
    // final SRG jar into build/libs. Ship the reobfuscated one.
    val reobfJar = named("reobfJar", Jar::class)

    register<Copy>("buildAndCollect") {
        group = "build"
        description = "Builds the mod jar and copies it to build/libs/{mod version}/"
        dependsOn(reobfJar)
        from(reobfJar.flatMap { it.archiveFile })
        into(rootProject.layout.buildDirectory.dir("libs/${sc.properties["mod.version"]}"))
    }
}

// Publishing to Modrinth and CurseForge: `./gradlew publishMods` (tokens come from the environment).
publishMods {
    file = tasks.named("reobfJar", Jar::class).flatMap { it.archiveFile }
    displayName = "PermaLAN ${sc.properties["mod.version"]} (Forge ${sc.current.version})"
    version = "${sc.properties["mod.version"]}+${sc.current.version}-forge"
    changelog = providers.environmentVariable("CHANGELOG").orElse("See https://github.com/Gnevoo/permalan/releases")
    type = STABLE
    modLoaders.add("forge")
    dryRun = providers.environmentVariable("MODRINTH_TOKEN").orNull == null

    val mcReleases = sc.properties.rawOrNull("mod", "mc_releases")?.asList().orEmpty().map { it.toString() }

    modrinth {
        accessToken = providers.environmentVariable("MODRINTH_TOKEN")
        projectId = sc.properties["publish.modrinth"]
        minecraftVersions.addAll(mcReleases)
        requires("kotlin-for-forge")
    }
    curseforge {
        accessToken = providers.environmentVariable("CURSEFORGE_TOKEN")
        projectId = sc.properties["publish.curseforge"]
        minecraftVersions.addAll(mcReleases)
        javaVersions.add(requiredJava)
        clientRequired = true
        serverRequired = false
        requires("kotlin-for-forge")
    }
}