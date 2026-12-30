plugins {
    kotlin("jvm") version "2.1.20"
    kotlin("plugin.spring") version "2.1.20"
    id("org.springframework.boot") version "3.5.16"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "com.papertrading"
version = "0.1.0"

kotlin { jvmToolchain(21) }
repositories { mavenCentral() }

// Security patches released after the Spring Boot 3.5 BOM.
extra["jackson-bom.version"] = "2.21.10"
extra["postgresql.version"] = "42.7.15"
extra["tomcat.version"] = "10.1.63"

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-websocket")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.security:spring-security-crypto")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("org.rocksdb:rocksdbjni:9.10.0")
    implementation("com.github.luben:zstd-jni:1.5.7-6")
    implementation("org.postgresql:postgresql")
    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("com.github.ben-manes.caffeine:caffeine")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.testcontainers:postgresql:1.21.3")
    testImplementation("org.testcontainers:junit-jupiter:1.21.3")
}

tasks.withType<Test> { useJUnitPlatform() }
kotlin.compilerOptions { freeCompilerArgs.add("-Xjsr305=strict") }
