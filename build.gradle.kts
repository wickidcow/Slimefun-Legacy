import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import com.gorylenko.GitPropertiesPluginExtension
import groovy.json.JsonSlurper
import org.gradle.api.artifacts.ExternalModuleDependency
import org.gradle.api.attributes.java.TargetJvmVersion
import org.gradle.api.tasks.bundling.AbstractArchiveTask
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.tasks.testing.logging.TestLogEvent
import org.gradle.language.jvm.tasks.ProcessResources
import java.time.Instant
import java.time.format.DateTimeFormatter

plugins {
    java
    `maven-publish`
    alias(libs.plugins.spotless)
    alias(libs.plugins.shadow)
    alias(libs.plugins.git.properties)
}
group = "com.github.slimefun"
version = resolveVersion()

java {
    // Build on Java 25 for Paper 26.x compatibility while still emitting Java 21
    // bytecode for existing addon/server deployments.
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
    withSourcesJar()
}

abstract class WriteCompatibilityCompileClasspath : DefaultTask() {
    // Absolute paths are the report's contents, so moving an unchanged JAR must
    // invalidate this task too. Do not normalize paths with @Classpath.
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.ABSOLUTE)
    abstract val compileClasspath: ConfigurableFileCollection

    @get:OutputFile
    abstract val outputFile: RegularFileProperty

    @TaskAction
    fun writeClasspath() {
        val output = outputFile.get().asFile
        output.parentFile.mkdirs()
        output.writeText(
            compileClasspath.files
                .map { it.absolutePath }
                .sorted()
                .joinToString(separator = System.lineSeparator(), postfix = System.lineSeparator())
        )
    }
}

/** Derive runtime support routing from the same reviewed identities used by the addon packager. */
abstract class GenerateMaintainedAddonSupportMetadata : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceMatrix: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val officialReleaseLock: RegularFileProperty

    @get:OutputFile
    abstract val outputFile: RegularFileProperty

    @TaskAction
    fun generate() {
        val parser = JsonSlurper()
        val matrix = parser.parse(sourceMatrix.get().asFile, "UTF-8") as? Map<*, *>
            ?: error("The addon source matrix must be an object")
        val lock = parser.parse(officialReleaseLock.get().asFile, "UTF-8") as? Map<*, *>
            ?: error("The official addon release lock must be an object")
        val matrixRevision = matrix["bundle_revision"]
        val lockRevision = lock["bundle_revision"]
        require(matrix["schema"] == 1 && lock["schema"] == 1
            && matrixRevision is Int && matrixRevision > 0 && lockRevision is Int && lockRevision > 0) {
            "The addon support catalogue requires valid source and release-lock schemas/revisions"
        }
        val sources = matrix["addons"] as? List<*> ?: error("The source matrix has no addons")
        val releases = lock["releases"] as? List<*> ?: error("The release lock has no releases")
        val sourceByRepository = sources.associate { value ->
            val row = value as? Map<*, *> ?: error("Invalid addon source row")
            val repository = row["repository"] as? String ?: error("Missing addon source repository")
            val sourceCommit = row["source_commit"] as? String ?: error("Missing addon source commit")
            require(Regex("wickidcow/(?:SF_[A-Za-z0-9_]+|WorldEditSlimefun)").matches(repository)
                && Regex("[0-9a-f]{40}").matches(sourceCommit)) { "Invalid addon source identity: $repository" }
            repository to sourceCommit
        }
        require(sourceByRepository.size == sources.size) { "Duplicate addon source repository" }
        val repositories = mutableSetOf<String>()
        val identities = mutableSetOf<List<String>>()
        val rows = releases.mapNotNull { value ->
            val row = value as? Map<*, *> ?: error("Invalid official addon release row")
            fun field(key: String) = row[key] as? String ?: error("Missing addon support field: $key")
            val repository = field("repository")
            val pluginName = field("plugin_name")
            val mainClass = field("main_class")
            val pluginVersion = field("plugin_version")
            val sourceCommit = field("source_commit")
            require(Regex("wickidcow/(?:SF_[A-Za-z0-9_]+|WorldEditSlimefun)").matches(repository)
                && Regex("[A-Za-z0-9_.-]+").matches(pluginName)
                && Regex("[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)*").matches(mainClass)
                && Regex("[A-Za-z0-9][A-Za-z0-9.+_-]{0,127}").matches(pluginVersion)
                && Regex("[0-9a-f]{40}").matches(sourceCommit)) {
                "Invalid addon support identity: $repository"
            }
            require(repositories.add(repository)
                && identities.add(listOf(pluginName, mainClass, pluginVersion))) {
                "Duplicate addon support repository or descriptor identity: $repository"
            }
            // Core development can precede publication of an addon source pin. Omit unmatched records;
            // release completeness remains the packager's gate, not a prerequisite for compiling core.
            if (sourceByRepository[repository] == sourceCommit) {
                listOf(pluginName, mainClass, pluginVersion, repository).joinToString("|")
            } else {
                null
            }
        }.sorted()
        val output = outputFile.get().asFile
        output.parentFile.mkdirs()
        output.writeText("# Generated from the canonical source and official release locks.\n"
            + "schema=1\n" + rows.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
    }
}

val generateMaintainedAddonSupportMetadata = tasks.register<GenerateMaintainedAddonSupportMetadata>(
    "generateMaintainedAddonSupportMetadata"
) {
    sourceMatrix.set(layout.projectDirectory.file("compatibility/sfl-addon-release-matrix.json"))
    officialReleaseLock.set(layout.projectDirectory.file("compatibility/r160-official-addon-releases.json"))
    outputFile.set(layout.buildDirectory.file("generated/addon-support/maintained-addon-support.txt"))
}

tasks.register<WriteCompatibilityCompileClasspath>("writeCompatibilityCompileClasspath") {
    compileClasspath.from(configurations.compileClasspath)
    outputFile.set(layout.projectDirectory.file(
        providers.gradleProperty("compatibilityClasspathOutput")
            .orElse("build/compatibility/compile-classpath.txt").get()
    ))
}

tasks.compileJava {
    options.encoding = "UTF-8"
    options.release.set(21)
    if (providers.gradleProperty("slimefunDeprecationReport").isPresent) {
        options.compilerArgs.add("-Xlint:deprecation")
        options.compilerArgs.add("-Xlint:removal")
        options.compilerArgs.add("-Xmaxwarns")
        options.compilerArgs.add("1000")
    }
}
tasks.compileTestJava {
    options.encoding = "UTF-8"
    options.release.set(21)
}

tasks.withType<AbstractArchiveTask>().configureEach {
    // Phase 1L: release artifacts must not depend on filesystem traversal order
    // or the wall-clock timestamps of files on the build runner.
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

repositories {
    mavenCentral()
    maven("https://hub.spigotmc.org/nexus/content/repositories/snapshots")
    // Dynamic Paper API versions must query the PaperMC repository only.
    // Unrelated Maven repositories (notably PlaceholderAPI mirrors) may return
    // 5xx for Paper metadata and otherwise fail an unrelated Java-only build.
    val paperMcRepository = maven("https://repo.papermc.io/repository/maven-public/")
    exclusiveContent {
        forRepositories(paperMcRepository)
        filter { includeGroup("io.papermc.paper") }
    }
    maven("https://maven.norain.city/snapshots")
    maven("https://jitpack.io")
    maven("https://maven.enginehub.org/repo/")
    maven("https://repo.extendedclip.com/content/repositories/placeholderapi")
    maven("https://nexus.neetgames.com/repository/maven-public")
    maven("https://repo.walshy.dev/public")
    // CodeMC publishes both the pinned mcMMO API and Orebfuscator API.
    // Exclusive repositories cannot serve unlisted groups; keep both here
    // or Gradle will exclude CodeMC from net.imprex:orebfuscator-api:5.3.0.
    val codeMcRepository = maven("https://repo.codemc.io/repository/maven-public/")
    exclusiveContent {
        forRepositories(codeMcRepository)
        filter {
            includeGroup("com.gmail.nossr50.mcMMO")
            includeGroup("net.imprex")
        }
    }
}
val supportedPaperApiVersion = libs.versions.paperApi.get()
val selectedPaperApiVersion = providers.gradleProperty("paperApiVersion").orElse(supportedPaperApiVersion)
// MockBukkit 4.110.0's published tag explicitly targets Paper 1.21.11.
// Keep its unit-test runtime on that exact API generation so MockBukkit's
// generated registries match the Bukkit/Paper classes loaded by the tests.
val mockBukkitPaperApiVersion = "1.21.11-R0.1-SNAPSHOT"

fun ExternalModuleDependency.requireBuildJvm25() {
    // Paper 26.3 publishes Java 25 API classes. Slimefun is compiled by a Java 25
    // toolchain but intentionally emits Java 21 bytecode, so only the production
    // Paper dependency needs to advertise the build JVM rather than Slimefun's
    // bytecode floor.
    attributes {
        attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25)
    }
}

dependencies {
    // Primary compatibility target: real Paper 26.3 API.
    compileOnly("io.papermc.paper:paper-api:${selectedPaperApiVersion.get()}") {
        requireBuildJvm25()
    }
    compileOnly(libs.jsr305)
    compileOnly(libs.lombok)
    annotationProcessor(libs.lombok)
    testCompileOnly(libs.lombok)
    testAnnotationProcessor(libs.lombok)

    compileOnly(libs.log4j.core)
    testImplementation(libs.junit.jupiter)
    // Executable Android listener-harvest remainder tests mock the menu/world boundary.
    testImplementation("org.mockito:mockito-core:5.18.0")
    testImplementation(libs.mockbukkit)
    // Test-harness target: exact Paper API declared by MockBukkit 4.110.0.
    // This is intentionally independent from selectedPaperApiVersion; Paper 26.2
    // runtime compatibility is covered by the real-server runtime-smoke workflow.
    testImplementation("io.papermc.paper:paper-api:$mockBukkitPaperApiVersion")
    testImplementation(libs.sqlite.jdbc)
    testImplementation(libs.jsr305)
    // Controlled contributor-profile tests execute Dough's GameProfile conversion without a real server.
    testImplementation(libs.authlib) { exclude(group = "*", module = "*") }
    testRuntimeOnly(libs.junit.platform.launcher)
    implementation(libs.dough.api)
    implementation(libs.unirest.java) {
        exclude(group = "com.google.code.gson", module = "gson")
    }
    implementation(libs.hikaricp)
    implementation(libs.postgresql)
    implementation("org.bstats:bstats-bukkit:3.2.1")
    compileOnly(libs.worldedit.core) { exclude(group = "*", module = "*") }
    compileOnly(libs.worldedit.bukkit) { exclude(group = "*", module = "*") }
    compileOnly(libs.mcmmo) { exclude(group = "*", module = "*") }
    compileOnly(libs.placeholderapi) { exclude(group = "*", module = "*") }
    compileOnly(libs.clearlag.core) { exclude(group = "*", module = "*") }
    compileOnly(libs.itemsadder.api) { exclude(group = "*", module = "*") }
    compileOnly(libs.orebfuscator.api) { exclude(group = "*", module = "*") }
    compileOnly(libs.vault.api) { exclude(group = "*", module = "*") }
    compileOnly(libs.authlib) { exclude(group = "*", module = "*") }
    implementation(libs.commons.lang)
    implementation(libs.slimefun.comp.lib)
    implementation(libs.guizhanlib.updater)
    implementation(libs.guizhanlib.minecraft)
}

tasks.jar {
    enabled = false
}

sourceSets.main {
    java.exclude("**/package-info.java")
}
tasks.test {
    useJUnitPlatform()
    // SQLite JDBC loads a native library during storage tests. Java 25 requires explicit native access.
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    findProperty("slimefunRealDatabase")?.toString()?.let {
        systemProperty("slimefun.realDatabase", it)
    }
    testLogging {
        events = setOf(TestLogEvent.FAILED, TestLogEvent.SKIPPED)
        exceptionFormat = TestExceptionFormat.FULL
        showStackTraces = true
    }
}

spotless {
    java {
        palantirJavaFormat("2.90.0").style("PALANTIR")
        removeUnusedImports()
        formatAnnotations()
    }
}
val buildVersion = version.toString()
// SOURCE_DATE_EPOCH is set to the source commit timestamp by release CI. Local
// builds use the Unix epoch rather than the current wall clock so git.properties
// cannot make otherwise identical JARs differ.
val sourceDateEpoch = providers.environmentVariable("SOURCE_DATE_EPOCH").orElse("0").get().toLongOrNull() ?: 0L
val sourceCommit = providers.environmentVariable("SOURCE_COMMIT").orElse("unknown").get()
val gitBuildTime: String = DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochSecond(sourceDateEpoch))
configure<GitPropertiesPluginExtension> {
    keys = listOf(
        "git.build.time",
        "git.build.version",
        "git.source.commit",
        "git.commit.id.abbrev",
        "git.commit.id",
        "git.branch",
    )
    customProperty("git.build.version", buildVersion)
    customProperty("git.build.time", gitBuildTime)
    customProperty("git.source.commit", sourceCommit)
    gitPropertiesName = "git.properties"
    gitPropertiesResourceDir = layout.buildDirectory.dir("generated/git-properties").get().asFile
}
tasks.named<ProcessResources>("processResources") {
    dependsOn(tasks.named("generateGitProperties"))
    val pluginVersion = buildVersion
    inputs.property("version", pluginVersion)
    from("compatibility/release-baselines.json") {
        into("compatibility")
    }
    from(generateMaintainedAddonSupportMetadata.flatMap { it.outputFile }) {
        into("compatibility")
    }
    filesMatching("plugin.yml") {
        expand(mapOf("version" to pluginVersion))
    }
}

tasks.named("sourcesJar") {
    dependsOn(tasks.named("generateGitProperties"))
}
tasks.named<ShadowJar>("shadowJar") {
    archiveBaseName.set("Slimefun")
    archiveVersion.set(project.version.toString())
    archiveClassifier.set("")
    relocate("io.github.bakedlibs.dough", "io.github.thebusybiscuit.slimefun4.libraries.dough")
    relocate("io.papermc.lib", "io.github.thebusybiscuit.slimefun4.libraries.paperlib")
    relocate("kong.unirest", "io.github.thebusybiscuit.slimefun4.libraries.unirest")
    relocate("org.apache.commons.lang", "io.github.thebusybiscuit.slimefun4.libraries.commons.lang")
    relocate("net.guizhanss.guizhanlib", "io.github.thebusybiscuit.slimefun4.libraries.guizhanlib")
    relocate("org.bstats", "io.github.thebusybiscuit.slimefun4.libraries.bstats")
    /**exclude {
        it.path == "META-INF" || it.path.startsWith("META-INF/")
    }*/
}
tasks.build {
    dependsOn(tasks.named("shadowJar"))
}
publishing {
    publications {
        create<MavenPublication>("mavenJava") {
            artifact(tasks.named("shadowJar"))
            artifact(tasks.named("sourcesJar"))
            groupId = project.group.toString()
            artifactId = "Slimefun"
            version = project.version.toString()
        }
    }
    repositories {
        maven {
            url = if (project.version.toString().contains("SNAPSHOT")) {
                uri("https://maven.norain.city/snapshots")
            } else {
                uri("https://maven.norain.city/releases")
            }
            credentials {
                username = System.getenv("MAVEN_ACCOUNT")
                password = System.getenv("MAVEN_PASSWORD")
            }
        }
    }
}
fun Project.resolveVersion(): String {
    findProperty("projectVersion")?.toString()?.takeIf { it.isNotBlank() }?.let { return it }
    return "Legacy-SNAPSHOT"
}
