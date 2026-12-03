import java.util.zip.ZipFile

plugins {
    `java-test-fixtures`
}

dependencies {
    listOf(
        "net.kyori:adventure-api:5.2.0",
        "net.kyori:adventure-text-serializer-legacy:5.2.0",
        "net.kyori:adventure-text-serializer-plain:5.2.0",
        "org.yaml:snakeyaml:2.2",
        "com.google.code.gson:gson:2.14.0",
        "org.slf4j:slf4j-api:2.0.17",
    ).forEach {
        "compileOnly"(it)
        "testImplementation"(it)
    }
}

tasks.named<ProcessResources>("processResources") {
    val props = mapOf("version" to project.version.toString())
    inputs.properties(props)
    filesMatching("kr/hirest/plugman/core/version.properties") { expand(props) }
}

// The plugin jars take everything from this jar, so nothing of the test kit may be in it.
val verifyCoreJar = tasks.register("verifyCoreJar") {
    group = "verification"
    description = "Checks that the core jar holds nothing of the test kit."
    val jar = tasks.named<Jar>("jar").flatMap { it.archiveFile }
    inputs.file(jar)
    doLast {
        ZipFile(jar.get().asFile).use { zip ->
            val found = zip.entries().asSequence().map { it.name }.filter { "/testkit/" in it }.toList()
            check(found.isEmpty()) { "core jar contains the test kit: $found" }
        }
    }
}

tasks.named("check") { dependsOn(verifyCoreJar) }

// ConfigTest reads the config templates of the platforms.
tasks.named<Test>("test") {
    inputs.files(listOf("leaf", "velocity").map { rootProject.file("$it/src/main/resources/config.yml") })
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
