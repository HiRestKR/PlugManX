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
