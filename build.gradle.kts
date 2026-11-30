plugins {
    java
}

group = "app.tessera"
version = "0.1.0-SNAPSHOT"

val javafxVersion = providers.gradleProperty("javafxVersion").get()
val ghosttyfxVersion = providers.gradleProperty("ghosttyfxVersion").get()
val pty4jVersion = providers.gradleProperty("pty4jVersion").get()
val sshdVersion = providers.gradleProperty("sshdVersion").get()
val bouncyCastleVersion = providers.gradleProperty("bouncyCastleVersion").get()
val jacksonVersion = providers.gradleProperty("jacksonVersion").get()
val slf4jVersion = providers.gradleProperty("slf4jVersion").get()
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
    // Required by SSHD for Ed25519 keys.
    implementation("org.bouncycastle:bcprov-jdk18on:$bouncyCastleVersion")
    implementation("tools.jackson.core:jackson-databind:$jacksonVersion")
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

tasks.test {
    useJUnitPlatform()
    jvmArgumentProviders.add(RuntimeArguments(javafx))
    // UI tests save snapshots here for visual inspection.
    systemProperty("tessera.snapshots", layout.buildDirectory.dir("snapshots").get().asFile.path)
}

// Covers "run" and the task that IntelliJ creates to run or debug a main method.
tasks.withType<JavaExec>().configureEach {
    jvmArgumentProviders.add(RuntimeArguments(javafx))
}

tasks.register<JavaExec>("run") {
    group = "application"
    description = "Runs Tessera."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "app.tessera.TesseraApp"
    javaLauncher = javaToolchains.launcherFor(java.toolchain)
}
