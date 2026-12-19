plugins {
    java
    id("com.gradleup.shadow") version "9.3.1"
}

group = "io.github.imjustmario.radio"
version = "2.0.0"

repositories {
    mavenCentral()
    maven("https://hub.spigotmc.org/nexus/content/repositories/snapshots/")
    maven("https://repo.aikar.co/content/groups/aikar/")
    maven("https://jitpack.io")
}

dependencies {
    // Its bungeecord-chat 1.8-SNAPSHOT is gone from every repository; the release on Maven Central has the same classes.
    compileOnly("org.spigotmc:spigot-api:1.8.8-R0.1-SNAPSHOT") { isTransitive = false }
    compileOnly("net.md-5:bungeecord-chat:1.16-R0.4")

    implementation("co.aikar:acf-bukkit:0.5.1-SNAPSHOT")
    implementation("fr.mrmicky:fastinv:3.1.1")

    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
    options.release.set(17)
    options.compilerArgs.add("-parameters")
}

tasks.test { useJUnitPlatform() }

tasks.jar {
    enabled = false
}

tasks.shadowJar {
    archiveFileName.set("Radio.jar")
    archiveClassifier.set("")
    relocate("co.aikar.commands", "io.github.imjustmario.radio.libs.acf")
    relocate("co.aikar.locales", "io.github.imjustmario.radio.libs.locales")
    relocate("fr.mrmicky.fastinv", "io.github.imjustmario.radio.libs.fastinv")
}

tasks.build {
    dependsOn(tasks.shadowJar)
}
