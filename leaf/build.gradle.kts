plugins {
    java
    id("io.papermc.paperweight.userdev")
}

val bundle = providers.gradleProperty("leafDevBundle").get()
val api = providers.gradleProperty("leafApi").get()

dependencies { paperweight.devBundle("cn.dreeam.leaf", bundle) }

configurations.configureEach {
    resolutionStrategy.eachDependency {
        if (requested.group == "cn.dreeam.leaf" && requested.name == "leaf-api") {
            useVersion(api)
            because("the dev bundle asks for a moving snapshot")
        }
    }
}

tasks.jar {
    manifest { attributes("Built-Against" to "cn.dreeam.leaf:dev-bundle:$bundle", "Built-Against-Api" to api) }
}

// Not part of `test` or `build`: ./gradlew :leaf:benchmark -PbenchMain=kr.hirest.plugman.leaf.command.CommandBench -PbenchArgs=small
tasks.register<JavaExec>("benchmark") {
    group = "verification"
    description = "Runs a timing program of the test sources; it is never part of the build."
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = providers.gradleProperty("benchMain").orElse("kr.hirest.plugman.leaf.command.CommandBench")
    args((findProperty("benchArgs") as String?)?.split(" ") ?: emptyList<String>())
    jvmArgs("-Xmx1g")
    jvmArgs((findProperty("benchJvm") as String?)?.split(" ") ?: emptyList<String>())
}
