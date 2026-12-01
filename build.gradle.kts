import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import java.io.IOException
import java.util.Properties
import java.util.concurrent.TimeUnit

plugins {
    java
}

group = "app.tessera"
version = "0.11.0-SNAPSHOT"

/** The version shown to the user. */
val packageVersion = version.toString().removeSuffix("-SNAPSHOT")

val javafxVersion = providers.gradleProperty("javafxVersion").get()
val ghosttyfxVersion = providers.gradleProperty("ghosttyfxVersion").get()
val pty4jVersion = providers.gradleProperty("pty4jVersion").get()
val sshdVersion = providers.gradleProperty("sshdVersion").get()
val bouncyCastleVersion = providers.gradleProperty("bouncyCastleVersion").get()
val jacksonVersion = providers.gradleProperty("jacksonVersion").get()
val snakeyamlVersion = providers.gradleProperty("snakeyamlVersion").get()
val slf4jVersion = providers.gradleProperty("slf4jVersion").get()
val ikonliVersion = providers.gradleProperty("ikonliVersion").get()
val junitVersion = providers.gradleProperty("junitVersion").get()

// JavaFX and GhosttyFX select native artifacts through Maven profiles, which Gradle ignores.
// Linux x86_64 is the only target for now.
val javafxPlatform = "linux"
val ghosttyPlatform = "linux-x86_64"

repositories {
    mavenCentral()
}

// JavaFX goes on the module path; the application and its other libraries stay on the classpath.
val javafx = configurations.create("javafx") {
    isCanBeConsumed = false
    isTransitive = false
}

configurations.compileClasspath { exclude(group = "org.openjfx") }
configurations.runtimeClasspath { exclude(group = "org.openjfx") }
configurations.testCompileClasspath { exclude(group = "org.openjfx") }
configurations.testRuntimeClasspath { exclude(group = "org.openjfx") }

dependencies {
    listOf("base", "graphics", "controls").forEach {
        javafx("org.openjfx:javafx-$it:$javafxVersion:$javafxPlatform")
    }
    compileOnly(files(javafx))
    testCompileOnly(files(javafx))

    implementation("io.github.vlaaad:ghosttyfx-core:$ghosttyfxVersion")
    implementation("io.github.vlaaad:ghosttyfx-$ghosttyPlatform:$ghosttyfxVersion")
    implementation("org.jetbrains.pty4j:pty4j:$pty4jVersion")
    implementation("org.apache.sshd:sshd-core:$sshdVersion")
    implementation("org.apache.sshd:sshd-sftp:$sshdVersion")
    // Required by SSHD for Ed25519 keys.
    implementation("org.bouncycastle:bcprov-jdk18on:$bouncyCastleVersion")
    implementation("tools.jackson.core:jackson-databind:$jacksonVersion")
    // Reads the configuration of Tabby.
    implementation("org.snakeyaml:snakeyaml-engine:$snakeyamlVersion")
    // Font Awesome icons.
    implementation("org.kordamp.ikonli:ikonli-javafx:$ikonliVersion")
    implementation("org.kordamp.ikonli:ikonli-fontawesome6-pack:$ikonliVersion")
    implementation("org.slf4j:slf4j-api:$slf4jVersion")
    runtimeOnly("org.slf4j:slf4j-jdk14:$slf4jVersion")

    testImplementation(platform("org.junit:junit-bom:$junitVersion"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(27)
    }
}

/** JVM arguments shared by the application and its tests. */
class RuntimeArguments(@get:Classpath val modulePath: FileCollection) : CommandLineArgumentProvider {
    override fun asArguments() = listOf(
        "--enable-preview",
        "--module-path", modulePath.asPath,
        "--add-modules", "javafx.controls",
        "--enable-native-access=ALL-UNNAMED,javafx.graphics",
    )
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("--enable-preview", "-Xlint:deprecation,unchecked"))
}

tasks.processResources {
    val values = mapOf("version" to packageVersion)
    inputs.properties(values)
    filesMatching("app/tessera/version.properties") { expand(values) }
}

/** An invisible screen for the test windows, which would take the focus on the desktop. Closed after the build. */
abstract class VirtualScreen : BuildService<BuildServiceParameters.None>, AutoCloseable {

    private val server = try {
        // Xvfb chooses a free display and writes its number to the standard output.
        ProcessBuilder("Xvfb", "-displayfd", "1", "-screen", "0", "1920x1080x24", "-nolisten", "tcp")
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
    } catch (e: IOException) {
        throw GradleException("The tests need Xvfb: install it with \"sudo apt install xvfb\", "
            + "or use -PtestDisplay=desktop to show their windows on the desktop", e)
    }

    val display: String = ":" + (server.inputReader().readLine() ?: throw GradleException("Xvfb did not start"))

    override fun close() {
        server.destroy()
        if (!server.waitFor(5, TimeUnit.SECONDS)) {
            server.destroyForcibly()
        }
    }
}

val virtualScreen = gradle.sharedServices.registerIfAbsent("virtualScreen", VirtualScreen::class) {}

tasks.test {
    useJUnitPlatform()
    // The default of Gradle, 512 MiB, is not enough for the whole suite.
    maxHeapSize = "2g"
    if (providers.gradleProperty("testDisplay").orNull != "desktop") {
        usesService(virtualScreen)
        doFirst { environment("DISPLAY", virtualScreen.get().display) }
    }
    jvmArgumentProviders.add(RuntimeArguments(javafx))
    // The shells started by the tests must never change the history of the user, see TestShell.
    environment("HISTFILE", "")
    // Lets the tests replace the clipboard of the desktop with their own, see Fx.
    jvmArgs("--add-opens=javafx.graphics/javafx.scene.input=ALL-UNNAMED")
    systemProperty("tessera.expectedVersion", packageVersion)
    // UI tests save snapshots here for visual inspection.
    systemProperty("tessera.snapshots", layout.buildDirectory.dir("snapshots").get().asFile.path)
}

// Covers "run" and the task that IntelliJ creates to run or debug a main method.
tasks.withType<JavaExec>().configureEach {
    jvmArgumentProviders.add(RuntimeArguments(javafx))
    maxHeapSize = providers.gradleProperty("maxHeap").get()
}

tasks.register<JavaExec>("run") {
    group = "application"
    description = "Runs Tessera."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "app.tessera.TesseraApp"
    javaLauncher = javaToolchains.launcherFor(java.toolchain)
}

// VS Code starts Java by itself, so it does not get the options above. It reads them from this file,
// and takes the resources from the build, because it does not fill in the version. See .vscode.
tasks.register("ideArguments") {
    group = "ide"
    description = "Writes the Java options for editors that do not run Tessera with Gradle."
    dependsOn(tasks.processResources)
    val heap = providers.gradleProperty("maxHeap").get()
    val arguments = RuntimeArguments(javafx)
    val target = layout.buildDirectory.file("ide/java.args")
    inputs.files(javafx)
    inputs.property("heap", heap)
    outputs.file(target)
    doLast {
        // Java reads one quoted option from each line.
        target.get().asFile.writeText((listOf("-Xmx$heap") + arguments.asArguments()).joinToString("") {
            "\"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\"\n"
        })
    }
}

// --- Debian package ---

val licensesDirectory = layout.buildDirectory.dir("package/licenses")
val packageInput = layout.buildDirectory.dir("package/input")

/** Collects the license of every bundled library, and fails if one is missing. */
abstract class CollectLicenses : DefaultTask() {

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val libraries: ConfigurableFileCollection

    /** "name=file name" of each library. */
    @get:Input
    abstract val names: MapProperty<String, String>

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val texts: DirectoryProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val ownLicense: RegularFileProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @get:Inject
    abstract val files: FileSystemOperations

    @get:Inject
    abstract val archives: ArchiveOperations

    @TaskAction
    fun collect() {
        val folders = Properties()
        texts.file("libraries.properties").get().asFile.inputStream().use(folders::load)
        val jars = libraries.files.associateBy { it.name }
        val missing = mutableListOf<String>()
        files.delete { delete(output) }
        names.get().forEach { (name, fileName) ->
            val target = output.dir(name).get().asFile
            files.copy {
                from(archives.zipTree(jars.getValue(fileName))) {
                    include("META-INF/LICENSE*", "META-INF/NOTICE*")
                    eachFile { path = this.name }
                    includeEmptyDirs = false
                }
                into(target)
            }
            folders.getProperty(name)?.split(",")?.forEach { folder ->
                files.copy {
                    if (folder == "apache") from(ownLicense) else from(texts.dir(folder))
                    into(target)
                }
            }
            if (target.walk().none { it.isFile && it.name.contains("LICENSE") && it.length() > 0 }) {
                missing += name
            }
        }
        // libffi is compiled into the native library of JNA.
        files.copy { from(texts.dir("jna")); into(output.dir("jna")) }
        // The color schemes are in the JAR of Tessera.
        files.copy { from(texts.dir("color-schemes")); into(output.dir("color-schemes")) }
        files.copy { from(texts.file("SOURCES.txt")); into(output) }
        if (missing.isNotEmpty()) {
            throw GradleException("Libraries without a license, see packaging/licenses: $missing")
        }
    }
}

val collectLicenses = tasks.register<CollectLicenses>("collectLicenses") {
    description = "Collects the licenses of the bundled libraries."
    val artifacts = listOf(configurations.runtimeClasspath.get(), javafx)
    libraries.from(artifacts)
    names = providers.provider {
        artifacts.flatMap { it.resolvedConfiguration.resolvedArtifacts }.associate { it.name to it.file.name }
    }
    texts = layout.projectDirectory.dir(providers.gradleProperty("licenseTexts").orElse("packaging/licenses"))
    ownLicense = layout.projectDirectory.file("LICENSE")
    output = licensesDirectory
}

val preparePackage = tasks.register<Sync>("preparePackage") {
    description = "Puts together the files of the Debian package."
    into(packageInput)
    from(tasks.jar)
    from(configurations.runtimeClasspath)
    // Kept apart, because JavaFX must be on the module path.
    from(javafx) { into("javafx") }
    from("LICENSE", "NOTICE")
    from(collectLicenses) { into("licenses") }
}

tasks.register<Exec>("packageDeb") {
    group = "distribution"
    description = "Builds the Debian package. Use -PruntimeJdk=/path to choose the JDK 27 to bundle."
    dependsOn(preparePackage)
    val destination = layout.buildDirectory.dir("distributions").get().asFile
    val jdk = providers.gradleProperty("runtimeJdk")
        .orElse(javaToolchains.launcherFor(java.toolchain).map { it.metadata.installationPath.asFile.path }).get()
    val input = packageInput.get().asFile.path
    val jarName = tasks.jar.flatMap { it.archiveFileName }.get()
    doFirst { destination.mkdirs() }
    commandLine(
        "$jdk/bin/jpackage", "--type", "deb", "--name", "tessera", "--app-version", packageVersion,
        "--description", "Gestore di terminali locali e SSH", "--vendor", "Tessera",
        "--copyright", "Copyright 2026 Andrea Tasca", "--license-file", file("LICENSE").path,
        "--about-url", "https://github.com/atasc/tessera",
        "--linux-deb-maintainer", "atasc@users.noreply.github.com",
        "--linux-app-category", "utils", "--linux-menu-group", "System;TerminalEmulator;", "--linux-shortcut",
        "--icon", file("packaging/tessera.png").path,
        "--resource-dir", file("packaging/jpackage").path,
        // jpackage cannot see what the native libraries inside the JARs need. GTK brings the others.
        "--linux-package-deps", "libgtk-3-0t64 | libgtk-3-0, libgl1, libxxf86vm1, libfontconfig1",
        "--input", input, "--main-jar", jarName, "--main-class", "app.tessera.TesseraApp",
        // Java modules used by Tessera and its libraries. JavaFX is loaded from its own folder.
        "--add-modules", providers.gradleProperty("runtimeModules").get(),
        // Keeps the license files of the runtime, which the defaults of jpackage also do.
        "--jlink-options", "--strip-native-commands --strip-debug --no-man-pages --no-header-files",
        "--java-options", "-Xmx" + providers.gradleProperty("maxHeap").get(),
        "--java-options", "--enable-preview",
        "--java-options", "--module-path=\$APPDIR/javafx",
        "--java-options", "--add-modules=javafx.controls",
        "--java-options", "--enable-native-access=ALL-UNNAMED,javafx.graphics",
        "--dest", destination.path,
    )
}
