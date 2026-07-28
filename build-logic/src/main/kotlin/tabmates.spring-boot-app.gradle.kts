plugins {
    id("tabmates.spring-boot-service")
    id("org.springframework.boot")
    kotlin("plugin.spring")
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(libraries.findVersion("jvm").get().requiredVersion.toInt())
    }
}

allOpen {
    annotation("jakarta.persistence.Entity")
    annotation("jakarta.persistence.MappedSuperclass")
    annotation("jakarta.persistence.Embeddable")
}

springBoot {
    // Writes META-INF/build-info.properties into the jar so a running server can report the
    // version it was released as, rather than whatever was hardcoded at build time.
    buildInfo {
        // build.time changes on every invocation, which would make this task — and everything
        // downstream of it — miss the build cache on every run. The version is the part we need.
        excludes = setOf("time")
    }
}
