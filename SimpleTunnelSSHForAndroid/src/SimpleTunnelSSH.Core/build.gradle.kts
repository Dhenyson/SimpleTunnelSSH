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
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("com.github.mwiede:jsch:0.2.22")
    implementation("org.bouncycastle:bcprov-jdk18on:1.83")
    testImplementation(kotlin("test"))
}
