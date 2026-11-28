plugins {
    id("tabmates.spring-boot-app")
}

dependencies {
    implementation(projects.common)
    implementation(projects.notification)
    implementation(projects.tabgroup)
    implementation(projects.user)

    implementation(libs.kotlin.reflect)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.spring.boot.starter.rabbitmq)
    implementation(libs.spring.boot.starter.data.jpa)
    implementation(libs.spring.boot.starter.data.redis)
    implementation(libs.spring.boot.starter.mail)
    implementation(libs.spring.boot.starter.security)
    implementation(libs.springdoc.openapi.starter.webmvc.ui)

    implementation(libs.flyway.core)
    implementation(libs.spring.boot.flyway)
    runtimeOnly(libs.flyway.postgresql)
    runtimeOnly(libs.postgresql)

    testImplementation(libs.mockk.test)
}
