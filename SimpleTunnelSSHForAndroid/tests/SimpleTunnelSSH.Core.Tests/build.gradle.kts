plugins {
    kotlin("jvm")
}

tasks.withType<org.gradle.api.tasks.compile.JavaCompile>().configureEach {
    javaCompiler = javaToolchains.compilerFor {
        languageVersion = org.gradle.jvm.toolchain.JavaLanguageVersion.of(21)
    }
    options.release.set(17)
}

kotlin {
    jvmToolchain(21)

    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    testImplementation(project(":src:SimpleTunnelSSH.Core"))
    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.github.mwiede:jsch:0.2.22")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
}
