plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.spring) apply false
    alias(libs.plugins.spring.boot) apply false
    alias(libs.plugins.spring.dependency.management) apply false
    alias(libs.plugins.kotlin.jpa) apply false
}

group = "de.tabmates"

// The version every release artifact reports. Release CI passes -PAPP_VERSION=<tag without the v>
// through the Dockerfile's APP_VERSION build arg; gradle.properties supplies the local and PR
// fallback. Read through the provider API rather than System.getenv so the configuration cache
// tracks it as an input — org.gradle.configuration-cache is on for this build.
version = providers.gradleProperty("APP_VERSION").get()
description = "TabMates Server"

subprojects {
    group = rootProject.group
    version = rootProject.version
}