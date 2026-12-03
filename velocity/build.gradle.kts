val api = providers.gradleProperty("velocityApi").get()

// The proxy jar is not a published artifact and never a dependency of the build. Tests that need its classes read it from
// -PvelocityProxyJar=<path> and are skipped without it.
val proxyJar = providers.gradleProperty("velocityProxyJar").orNull?.let { file(it) }

dependencies {
    "compileOnly"("com.velocitypowered:velocity-api:$api")
    "testImplementation"("com.velocitypowered:velocity-api:$api")
    if (proxyJar != null) "testRuntimeOnly"(files(proxyJar))
}

tasks.named<Test>("test") {
    // the proxy classes write logs/ relative to the working directory
    workingDir = layout.buildDirectory.dir("test-work").get().asFile
    doFirst { workingDir.mkdirs() }
    if (proxyJar != null) {
        systemProperty("velocityProxyJar", proxyJar.absolutePath)
        inputs.file(proxyJar).withPathSensitivity(PathSensitivity.NONE)
    }
}

tasks.named<Jar>("jar") { manifest { attributes("Built-Against" to "com.velocitypowered:velocity-api:$api") } }
