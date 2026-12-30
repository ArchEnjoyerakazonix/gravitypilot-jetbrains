import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    id("org.jetbrains.kotlin.jvm") version "2.4.21"
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "dev.gravitypilot"
version = "0.1.0"

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        val localPyCharm = file("/opt/pycharm-2026.3.1")
        if (localPyCharm.isDirectory) {
            local(localPyCharm)
            bundledPlugin("com.intellij.platform.vcs")
            bundledPlugin("com.intellij.modules.jcef")
        } else {
            intellijIdeaCommunity("2024.3.6")
        }
        bundledPlugin("org.jetbrains.plugins.terminal")
    }

    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testRuntimeOnly("junit:junit:4.13.2") // Required by IDEA 2024.3 test logger (org.junit.rules.TestRule)
}

java {
    toolchain {
        val targetJdk = if (file("/opt/pycharm-2026.3.1").isDirectory) 27 else 21
        languageVersion.set(JavaLanguageVersion.of(targetJdk))
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(21)
}

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
        freeCompilerArgs.addAll(
            "-Xskip-metadata-version-check",
            "-jvm-default=no-compatibility"
        )
    }
}

intellijPlatform {
    instrumentCode.set(false)
    buildSearchableOptions.set(false)

    pluginConfiguration {
        id = "dev.gravitypilot.antigravity"
        name = "GravityPilot for Antigravity"
        version = "0.1.0"
        ideaVersion {
            sinceBuild = "243"
            untilBuild = provider { null }
        }
    }
}

tasks.test {
    useJUnitPlatform()
}
