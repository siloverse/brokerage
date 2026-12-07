import io.github.siloverse.build.SiloverseBuild

plugins {
    id("io.github.siloverse.jvm-library")
    id("org.jetbrains.kotlin.plugin.spring")
    id("org.jetbrains.kotlin.plugin.jpa")
    `java-test-fixtures`
}

allOpen {
    annotation("jakarta.persistence.Entity")
    annotation("jakarta.persistence.MappedSuperclass")
    annotation("jakarta.persistence.Embeddable")
}

dependencies {
    implementation(project(":fix"))
    implementation(project(":ledger"))

    implementation(platform(local.spring.modulith.bom))
    implementation(platform(local.siloverse.identifiers.bom))
    implementation(platform(local.siloverse.pagination.bom))

    api(local.kotlinx.coroutines.core)

    implementation(local.spring.modulith.starter.core)
    implementation(libs.spring.boot.starter.data.jpa)
    implementation(local.flyway.core)
    implementation(kotlin("reflect"))
    runtimeOnly(local.flyway.postgresql)
    runtimeOnly(local.postgresql)
    implementation(libs.bundles.spring.web)
    implementation(local.siloverse.identifiers.core)
    implementation(local.bundles.siloverse.pagination)
    implementation(libs.bundles.siloverse.observability)

    testFixturesImplementation(platform(SiloverseBuild.platformNotation))

    testFixturesApi("org.junit.jupiter:junit-jupiter")
    testFixturesApi(local.kotlinx.coroutines.test)

    testImplementation(local.spring.boot.starter.test)
    testImplementation(local.mockito.kotlin)
    testImplementation(local.spring.boot.webmvc.test)
    testImplementation(local.spring.boot.testcontainers)
    testImplementation(libs.testcontainers.postgresql)
}
// package-info.java only marks the api named interface; nothing for javadoc to render.
tasks.javadoc { exclude("**/package-info.java") }
