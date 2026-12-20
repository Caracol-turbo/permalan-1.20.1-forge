plugins {
    // Applies the right Loom variant for the Minecraft version
    id("dev.kikugie.loom-back-compat")
    kotlin("jvm")
    kotlin("plugin.serialization")
    id("me.modmuss50.mod-publish-plugin")
}

// DO NOT set group = ...!
version = sc.properties["mod.version"]
base.archivesName = "${sc.properties["mod.id"]}-fabric-${sc.current.version}"

val requiredJava: JavaVersion = when {
    sc.current.parsed >= "26.1" -> JavaVersion.VERSION_25
    sc.current.parsed >= "1.20.5" -> JavaVersion.VERSION_21
    else -> JavaVersion.VERSION_17
}

// The other loader's entrypoints don't compile here.
sourceSets.main {
    java.exclude("dev/permalan/neoforge/**")
    java.exclude("dev/permalan/forge/**")
}

dependencies {
    minecraft("com.mojang:minecraft:${sc.current.version}")
    // Applies Mojang Mappings on obfuscated versions
    loomx.applyMojangMappings()

    // Use `mod{dependency type}` even on 26.1+: loom-back-compat converts them
    modImplementation("net.fabricmc:fabric-loader:${sc.properties["deps.fabric_loader"]}")
    modImplementation("net.fabricmc.fabric-api:fabric-api:${sc.properties["deps.fabric_api"]}")
    modImplementation("net.fabricmc:fabric-language-kotlin:${sc.properties["deps.flk"]}")


    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5:${sc.properties["deps.kotlin"]}")
}

loom {
    fabricModJsonPath = rootProject.file("src/main/resources/fabric.mod.json")
    mixin {
        defaultRefmapName = "${sc.properties["mod.id"]}.refmap.json"
    }
    runConfigs.all {
        preferGradleTask = true
        runDirectory = rootProject.file("run")
    }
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
            "minecraft_version" to sc.properties["mod.mc_compat"],
            "java_version" to requiredJava.majorVersion,
            "mixin_java" to "JAVA_${requiredJava.majorVersion}",
        )
        inputs.properties(props)
        filesMatching(listOf("fabric.mod.json", "*.mixins.json", "pack.mcmeta")) { expand(props) }
        exclude("META-INF/neoforge.mods.toml", "permalan.neoforge.mixins.json", "META-INF/mods.toml")
    }

    withType<Jar> {
        from(rootProject.file("LICENSE")) { rename { "${it}_PermaLAN" } }
    }

    register<Copy>("buildAndCollect") {
        group = "build"
        description = "Builds the mod jar and copies it to build/libs/{mod version}/"
        from(loomx.modJar.flatMap { it.archiveFile })
        into(rootProject.layout.buildDirectory.dir("libs/${sc.properties["mod.version"]}"))
    }
}

// Publishing to Modrinth and CurseForge: `./gradlew publishMods` (tokens come from the environment).
publishMods {
    file = loomx.modJar.flatMap { it.archiveFile }
    displayName = "PermaLAN ${sc.properties["mod.version"]} (Fabric ${sc.current.version})"
    version = "${sc.properties["mod.version"]}+${sc.current.version}-fabric"
    changelog = providers.environmentVariable("CHANGELOG").orElse("See https://github.com/Gnevoo/permalan/releases")
    type = STABLE
    modLoaders.add("fabric")
    dryRun = providers.environmentVariable("MODRINTH_TOKEN").orNull == null

    val mcReleases = sc.properties.rawOrNull("mod", "mc_releases")?.asList().orEmpty().map { it.toString() }

    modrinth {
        accessToken = providers.environmentVariable("MODRINTH_TOKEN")
        projectId = sc.properties["publish.modrinth"]
        minecraftVersions.addAll(mcReleases)
        requires("fabric-api", "fabric-language-kotlin")
    }
    curseforge {
        accessToken = providers.environmentVariable("CURSEFORGE_TOKEN")
        projectId = sc.properties["publish.curseforge"]
        minecraftVersions.addAll(mcReleases)
        javaVersions.add(requiredJava)
        clientRequired = true
        serverRequired = false
        requires("fabric-api", "fabric-language-kotlin")
    }
}
