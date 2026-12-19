plugins {
    java
}

group = "io.github.imjustmario.radio"
version = "2.1.1"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

repositories {
    mavenCentral()
    maven("https://libraries.minecraft.net")
}

dependencies {
    // The 1.8 client's ogg decoder: every song is checked with it before players get it.
    implementation("com.paulscode:codecjorbis:20101023")
    implementation("com.paulscode:soundsystem:20120107")
    implementation("org.jcraft:jorbis:0.0.17")

    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile> { options.encoding = "UTF-8" }
tasks.test { useJUnitPlatform() }
tasks.jar {
    archiveFileName.set("radio-backend.jar")
    manifest { attributes("Main-Class" to "io.github.imjustmario.radio.backend.Main") }
    // One runnable jar: java -jar radio-backend.jar, and Check finds the decoder on the same classpath.
    from(configurations.runtimeClasspath.map { jars -> jars.map { zipTree(it) } })
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
}
