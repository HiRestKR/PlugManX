import java.io.DataInputStream
import java.net.URI
import java.util.zip.ZipFile

plugins {
    base
    id("io.papermc.paperweight.userdev") version "2.0.0-beta.24" apply false
}

allprojects {
    group = "kr.hirest.plugman"
    version = providers.gradleProperty("pluginVersion").get()
}

fun prop(name: String) = providers.gradleProperty(name).get()
val mirror = providers.gradleProperty("leafMirror").map { rootProject.file(it) }.orNull

subprojects {
    apply(plugin = "java")
    extensions.configure<JavaPluginExtension> { toolchain.languageVersion = JavaLanguageVersion.of(25) }
    repositories {
        if (mirror != null) maven(mirror.toURI()) {
            name = "leafMirror"
            content {
                includeGroup("cn.dreeam.leaf")
                includeGroup("me.lucko")
                includeGroup("com.github.thatsmusic99")
            }
        }
        mavenCentral()
        maven("https://repo.papermc.io/repository/maven-public/")
        maven("https://maven.leafmc.one/snapshots/") {
            name = "leafSnapshots"
            content { includeGroup("cn.dreeam.leaf") }
        }
    }
    dependencies {
        "testImplementation"(platform("org.junit:junit-bom:5.13.4"))
        "testImplementation"("org.junit.jupiter:junit-jupiter")
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }
    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.release = 25
    }
    tasks.withType<ProcessResources>().configureEach { filteringCharset = "UTF-8" }
    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        maxHeapSize = "512m"
    }
    tasks.withType<AbstractArchiveTask>().configureEach {
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
        filePermissions { unix("644") }
        dirPermissions { unix("755") }
    }
}

val jarNames = mapOf(
    "leaf" to "PlugManX-Leaf-${prop("mcVersion")}",
    "paper" to "PlugManX-Paper-${prop("mcVersion")}",
    "velocity" to "PlugManX-Velocity-${prop("velocityLine")}",
)

jarNames.forEach { (name, base) ->
    project(":$name") {
        val bundledCore = configurations.create("bundledCore") {
            isCanBeConsumed = false
            isTransitive = false
            attributes {
                attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
                attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
            }
        }
        dependencies {
            "compileOnly"(project(":core"))
            "testImplementation"(project(":core"))
            "bundledCore"(project(":core"))
        }
        tasks.named<Jar>("jar") {
            archiveFileName = "$base-${project.version}.jar"
            destinationDirectory = rootProject.layout.buildDirectory.dir("dist")
            from(bundledCore.elements.map { files -> files.map { zipTree(it) } }) {
                exclude("META-INF/MANIFEST.MF")
            }
            from(rootProject.file("LICENSE.md")) { into("META-INF") }
        }
        tasks.named<ProcessResources>("processResources") {
            val props = mapOf("version" to project.version.toString())
            inputs.properties(props)
            filesMatching(listOf("paper-plugin.yml", "velocity-plugin.json")) { expand(props) }
        }
    }
}

/** The classes that a class file names in its constant pool. */
fun classNames(bytes: ByteArray): Set<String> {
    val input = DataInputStream(bytes.inputStream())
    input.skipBytes(8)
    val count = input.readUnsignedShort()
    val texts = HashMap<Int, String>()
    val classes = ArrayList<Int>()
    val types = ArrayList<Int>()
    var i = 1
    while (i < count) {
        when (val tag = input.readUnsignedByte()) {
            1 -> texts[i] = input.readUTF()
            7 -> classes += input.readUnsignedShort()
            12 -> { input.skipBytes(2); types += input.readUnsignedShort() }
            16 -> types += input.readUnsignedShort()
            8, 19, 20 -> input.skipBytes(2)
            15 -> input.skipBytes(3)
            5, 6 -> { input.skipBytes(8); i++ }
            3, 4, 9, 10, 11, 17, 18 -> input.skipBytes(4)
            else -> error("constant pool tag $tag")
        }
        i++
    }
    val inTypes = Regex("L([^;<]+)[;<]")
    return (classes.map { texts.getValue(it).trimStart('[').removePrefix("L").removeSuffix(";") } +
        types.flatMap { type -> inTypes.findAll(texts.getValue(type)).map { it.groupValues[1] } }).toSet()
}

val verifyJars = tasks.register("verifyJars") {
    group = "verification"
    description = "Checks that every jar holds only its own platform and core, and everything it needs to start."
    dependsOn(jarNames.keys.map { ":$it:jar" })
    val dist = layout.buildDirectory.dir("dist")
    val pluginVersion = version.toString()
    val names = jarNames
    doLast {
        val mainClasses = mapOf("leaf" to "PlugManLeaf", "paper" to "PlugManPaper", "velocity" to "PlugManVelocity")
        names.forEach { (module, base) ->
            val main = "kr/hirest/plugman/$module/${mainClasses[module]}"
            val descriptor = if (module == "velocity") "velocity-plugin.json" else "paper-plugin.yml"
            val files = setOf("META-INF/MANIFEST.MF", "META-INF/LICENSE.md", "messages.yml", "config.yml", descriptor)
            val packages = listOf("kr/hirest/plugman/core/", "kr/hirest/plugman/$module/") +
                if (module == "velocity") emptyList() else listOf("bukkit/com/rylinaux/plugman/api/")
            ZipFile(dist.get().file("$base-$pluginVersion.jar").asFile).use { zip ->
                val entries = zip.entries().asSequence().map { it.name }.filterNot { it.endsWith("/") }.toList()
                val foreign = entries.filter { entry -> entry !in files && packages.none { entry.startsWith(it) } }
                check(foreign.isEmpty()) { "$module jar contains foreign entries: $foreign" }
                val missing = (files + "$main.class").filter { it !in entries }
                check(missing.isEmpty()) { "$module jar lacks required entries: $missing" }
                check(entries.any { it.startsWith("kr/hirest/plugman/core/") && it.endsWith(".class") }) {
                    "$module jar contains no core class"
                }
                val own = listOf("kr/hirest/plugman/", "bukkit/com/rylinaux/plugman/")
                val absent = entries.filter { it.endsWith(".class") }.flatMap { entry ->
                    classNames(zip.getInputStream(zip.getEntry(entry)).use { it.readBytes() })
                        .filter { name -> own.any { name.startsWith(it) } && "$name.class" !in entries }.map { "$it (used by $entry)" }
                }
                check(absent.isEmpty()) { "$module jar lacks classes: $absent" }
                val text = zip.getInputStream(zip.getEntry(descriptor)).use { it.readBytes().decodeToString() }
                check("\${" !in text && pluginVersion in text && main.replace('/', '.') in text) {
                    "$module jar: $descriptor has no expanded version or the wrong main class"
                }
            }
            logger.lifecycle("$base-$pluginVersion.jar ok")
        }
    }
}

// The API that other plugins compile against must not drift between the two server platforms.
val verifyApiTwins = tasks.register("verifyApiTwins") {
    group = "verification"
    description = "Checks that leaf and paper carry the same public API sources."
    val root = rootDir
    doLast {
        fun sources(module: String) = File(root, "$module/src/main/java/bukkit").walk().filter { it.isFile }
            .associate { it.relativeTo(File(root, module)).invariantSeparatorsPath to it.readText() }
        val leaf = sources("leaf")
        check(leaf.isNotEmpty()) { "bukkit.com.rylinaux.plugman.api is missing" }
        check(leaf == sources("paper")) { "bukkit.com.rylinaux.plugman.api differs between leaf and paper" }
        logger.lifecycle("${leaf.size} API sources are identical in leaf and paper")
    }
}

// ./gradlew mirrorLeaf -PleafMirror=<directory outside the repository>
tasks.register("mirrorLeaf") {
    group = "build setup"
    description = "Copies everything the build takes from the Leaf repository into the directory given with -PleafMirror."
    val target = mirror
    val bundle = prop("leafDevBundle")
    val extras = listOf(
        "me.lucko:spark-paper" to prop("leafSparkPaper"),
        "me.lucko:spark-api" to prop("leafSparkApi"),
        "com.github.thatsmusic99:ConfigurationMaster-API" to prop("leafConfigurationMaster"),
    )
    val artifacts = listOf("cn.dreeam.leaf:dev-bundle" to bundle, "cn.dreeam.leaf:leaf-api" to prop("leafApi")) + extras
    doLast {
        fun folderOf(version: String) = version.replace(Regex("""-\d{8}\.\d{6}-\d+$"""), "-SNAPSHOT")
        val directory = checkNotNull(target) { "-PleafMirror is missing" }
        artifacts.forEach { (id, pinned) ->
            val (artifactGroup, artifact) = id.split(":")
            val folder = folderOf(pinned)
            val base = "${artifactGroup.replace('.', '/')}/$artifact/$folder/$artifact-$pinned"
            val extensions = listOfNotNull(
                "pom",
                // ConfigurationMaster-API is published without Gradle metadata
                "module".takeIf { artifact != "ConfigurationMaster-API" },
                if (artifact == "dev-bundle") "zip" else "jar",
            )
            extensions.forEach { extension ->
                val path = "$base.$extension"
                val out = File(directory, path)
                if (!out.exists()) {
                    out.parentFile.mkdirs()
                    val part = File(out.path + ".part")
                    URI("https://maven.leafmc.one/snapshots/$path").toURL().openStream().use { input ->
                        part.outputStream().use { input.copyTo(it) }
                    }
                    check(part.renameTo(out)) { "cannot write $out" }
                    logger.lifecycle("copied $path")
                }
            }
        }
        val module = File(directory, "cn/dreeam/leaf/dev-bundle/${folderOf(bundle)}/dev-bundle-$bundle.module").readText()
        extras.forEach { (id, pinned) ->
            val name = Regex.escape(id.substringAfter(':'))
            val asked = Regex("""\s"module": "$name",\s*"version": \{\s*"requires": "([^"]+)""").findAll(module)
                .map { it.groupValues[1] }.toSet()
            check(asked == setOf(pinned)) { "dev bundle $bundle asks for $id $asked, but gradle.properties pins $pinned" }
        }
    }
}

tasks.named("check") { dependsOn(verifyJars, verifyApiTwins) }
tasks.named("build") { dependsOn(jarNames.keys.map { ":$it:build" }, ":core:build") }
