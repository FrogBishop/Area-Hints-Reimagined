plugins {
    id("net.fabricmc.fabric-loom") version "1.18.4"
}

val gameVersion = stonecutter.current.version
group = "io.github.imsng1019"
version = "${property("modVersion")}+${gameVersion}"
base.archivesName = "area-hints-reimagined"

repositories {
    exclusiveContent {
        forRepository { maven("https://api.modrinth.com/maven") }
        filter { includeGroup("maven.modrinth") }
    }
    exclusiveContent {
        forRepository { maven("https://repo.bluecolored.de/releases") }
        filter { includeModule("de.bluecolored", "bluemap-api") }
    }
    mavenCentral()
}

val worldMap = "maven.modrinth:xaeros-world-map:${property("xaeroWorldMap")}"
val minimap = "maven.modrinth:xaeros-minimap:${property("xaeroMinimap")}"
val blueMapApi = "de.bluecolored:bluemap-api:${property("blueMapApi")}"
val xaeroBundle = configurations.create("xaeroBundle") { isTransitive = false }
val extractXaeroLib = tasks.register<Sync>("extractXaeroLib") {
    from({ zipTree(xaeroBundle.singleFile) }) {
        include("META-INF/jars/xaerolib-*.jar")
        eachFile { path = name }
        includeEmptyDirs = false
    }
    into(layout.buildDirectory.dir("xaero-lib"))
}
val xaeroLib = files(fileTree(layout.buildDirectory.dir("xaero-lib")) { include("*.jar") })
    .builtBy(extractXaeroLib)
val testMaps = providers.gradleProperty("testMapMods.$gameVersion")
    .orElse(providers.gradleProperty("testMapMods")).orNull.orEmpty().split(",").toSet()

dependencies {
    minecraft("com.mojang:minecraft:$gameVersion")
    implementation("net.fabricmc:fabric-loader:${property("fabricLoader")}")
    implementation("net.fabricmc.fabric-api:fabric-api:${property("fabricApi")}")
    add(xaeroBundle.name, worldMap)
    compileOnly(worldMap)
    compileOnly(minimap)
    compileOnly(xaeroLib)
    compileOnly(blueMapApi)
    testImplementation(blueMapApi)
    testImplementation("junit:junit:4.13.2")
    if ("world" in testMaps) runtimeOnly(worldMap)
    if ("mini" in testMaps) runtimeOnly(minimap)
    if ("world" in testMaps || "mini" in testMaps) runtimeOnly(xaeroLib)
    if ("blue" in testMaps) {
        val blueDist="maven.modrinth:bluemap:${property("blueMap")}"
        val bundle=configurations.create("blueMapTestBundle") { isTransitive=false }
        add(bundle.name,blueDist)
        val libs=tasks.register<Sync>("extractBlueMapTestLibs") {
            from({zipTree(bundle.singleFile)}) {
                include("META-INF/jars/*.jar")
                eachFile {path=name}
                includeEmptyDirs=false
            }
            into(layout.buildDirectory.dir("bluemap-test-libs"))
        }
        runtimeOnly(blueDist)
        runtimeOnly(files(fileTree(layout.buildDirectory.dir("bluemap-test-libs")) {include("*.jar")}).builtBy(libs))
    }
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}
val testDedicatedServer = providers.gradleProperty("acceptMinecraftEula").map(String::toBooleanStrict).orElse(false)
fabricApi.configureTests {
    createSourceSet = true
    modId = "ahr_gametest"
    enableGameTests = false
    enableClientGameTests = true
    eula = testDedicatedServer
}
// A third-party client run exercises the real map screens in one temporary world.
tasks.named<ProcessResources>("processGametestResources") {
    val entries = if (testMaps.any { it.isNotEmpty() }) listOf("MapIntegrationGameTest")
        else listOf("RegionGameTest", "OutlineGameTest", "SettingsFormsGameTest")
    val names = entries.joinToString(",") { "\"io.github.imsng1019.ahr.client.$it\"" }
    inputs.property("clientTests", names)
    filesMatching("fabric.mod.json") { expand("clientTests" to names) }
}
loom.runs.named("clientGameTest") {
    property("ahr.testDedicatedServer", testDedicatedServer.get().toString())
    if ("blue" in testMaps)
        property("ahr.testClientJar", gradle.gradleUserHomeDir.resolve("caches/fabric-loom/$gameVersion/minecraft-client.jar").absolutePath)
}
dependencies { add("gametestCompileOnly", blueMapApi) }
tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = 25
}
tasks.processResources {
    val metadata = mapOf("version" to project.version, "minecraft" to gameVersion,
        "loader" to project.property("fabricLoader"), "api" to project.property("fabricApi"))
    inputs.properties(metadata)
    filesMatching("fabric.mod.json") { expand(metadata) }
}
tasks.jar { from(rootProject.file("LICENSE")) }
