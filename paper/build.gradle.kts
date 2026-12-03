plugins {
    java
    id("io.papermc.paperweight.userdev")
}

val bundle = providers.gradleProperty("paperDevBundle").get()

dependencies { paperweight.paperDevBundle(bundle) }

tasks.jar { manifest { attributes("Built-Against" to "io.papermc.paper:dev-bundle:$bundle") } }
