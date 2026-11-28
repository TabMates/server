import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    kotlin("jvm")
    kotlin("plugin.spring")
    id("io.spring.dependency-management")
    id("tabmates.ktlint")
}

repositories {
    mavenCentral()
}

dependencyManagement {
    imports {
        mavenBom("org.springframework.boot:spring-boot-dependencies:${libraries.findVersion("spring-boot").get()}") {
            // The BOM manages Kotlin too, and the plugin applies it to every configuration — including
            // ktlint's, whose embedded compiler breaks when forced to a newer Kotlin ("Extensions storage
            // is not registered"). Pin it to the Kotlin we compile with so stdlib and compiler agree.
            bomProperty("kotlin.version", libraries.findVersion("kotlin").get().requiredVersion)
        }
    }
}

val jvmVersion = libraries.findVersion("jvm").get().requiredVersion

configure<KotlinJvmProjectExtension> {
    jvmToolchain(jvmVersion.toInt())
}

tasks.withType<KotlinCompile> {
    compilerOptions {
        freeCompilerArgs.addAll("-Xjsr305=strict", "-Xannotation-default-target=param-property")
        jvmTarget = JvmTarget.fromTarget(jvmVersion)
    }
}

tasks.withType<Test> {
    useJUnitPlatform()
}
