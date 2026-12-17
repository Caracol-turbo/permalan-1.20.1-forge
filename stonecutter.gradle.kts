plugins {
    id("dev.kikugie.stonecutter")
    kotlin("jvm") version "2.4.21" apply false
    kotlin("plugin.serialization") version "2.4.21" apply false
    id("net.neoforged.moddev") version "2.0.148" apply false
    id("me.modmuss50.mod-publish-plugin") version "2.2.1" apply false
}

stonecutter active "1.21.1-fabric"

// See https://stonecutter.kikugie.dev/wiki/config/params
stonecutter parameters {
    val (version, loader) = current.project.split('-', limit = 2)
    properties {
        tags(version, loader)
    }
    // Lets sources use `//? if fabric {` and `//? if neoforge {`
    constants {
        match(loader, "fabric", "neoforge")
    }
    replacements {
        string(current.parsed >= "1.21.11") {
            replace("ResourceLocation", "Identifier")
            replace("import net.minecraft.Util\n", "import net.minecraft.util.Util\n")
        }
        string(current.parsed >= "1.21.9") {
            replace("import net.minecraft.client.gui.screens.EditServerScreen;", "import net.minecraft.client.gui.screens.ManageServerScreen;")
            replace("@Mixin(EditServerScreen.class)", "@Mixin(ManageServerScreen.class)")
        }
    }
}
