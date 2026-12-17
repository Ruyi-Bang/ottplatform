plugins {
    alias(libs.plugins.dependencyManagement)
    alias(libs.plugins.springBoot)
    id("java")
}

group = "org.ruyibang"
version = (findProperty("projectVersion") as? String ?: "0.0-SNAPSHOT")



dependencies {
    implementation(platform("org.springframework.ai:spring-ai-bom:1.0.3"))
    implementation("org.ruyibang:ottplatform.core:[0.0,)")
    implementation("org.ruyibang:ottplatform.entity:[0.0,)")

    implementation("org.springframework.boot:spring-boot-starter-actuator")

    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:2.8.17")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.apache.commons:commons-lang3")
    implementation("org.springframework.boot:spring-boot-starter-validation")

    implementation("org.springframework.ai:spring-ai-starter-model-openai")
    implementation("org.springframework.boot:spring-boot-starter-webflux")
    implementation("com.maxmind.geoip2:geoip2:4.1.0")
    implementation("software.amazon.awssdk:s3:2.25.60")
    implementation("software.amazon.awssdk:url-connection-client:2.25.60")
    runtimeOnly("org.postgresql:postgresql")

    compileOnly("org.projectlombok:lombok")
    annotationProcessor("org.projectlombok:lombok")

    // Use Spring Boot-managed JUnit versions and explicitly install the discovery engine.
    testImplementation("org.junit.jupiter:junit-jupiter-api")
    testImplementation("org.junit.jupiter:junit-jupiter-params")
    testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testRuntimeOnly("org.junit.platform:junit-platform-console")
}

tasks.test {
    useJUnitPlatform { includeEngines("junit-jupiter") }
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// Keep local credentials available to bootRun but out of distributed JARs.
tasks.withType<Jar>().configureEach {
    exclude("**/application-local.properties")
}

// Explicit class selectors avoid Gradle test-name discovery/filter discrepancies.
tasks.register<JavaExec>("starClosetRegression") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("org.junit.platform.console.ConsoleLauncher")
    args("execute", "--fail-if-no-tests", "--details=tree", "--disable-ansi-colors")
    args("--select-class=RuyiBang.ottPlatform.starcloset.StarClosetImageCompressionTest")
    args("--select-class=RuyiBang.ottPlatform.starcloset.StarClosetCatalogCacheRefreshTest")
    args("--select-class=RuyiBang.ottPlatform.starcloset.StarClosetRetailerRankingTest")
    args("--select-class=RuyiBang.ottPlatform.starcloset.StarClosetIngestionQualityTest")
    args("--select-class=RuyiBang.ottPlatform.starcloset.StarClosetEventResearchStateTest")
    args("--select-class=RuyiBang.ottPlatform.starcloset.StarClosetAiOrchestrationServiceTest")
    args("--select-class=RuyiBang.ottPlatform.starcloset.StarClosetEventResearchServiceTest")
    args("--select-class=RuyiBang.ottPlatform.starcloset.StarClosetOperationalReadinessTest")
    args("--select-class=RuyiBang.ottPlatform.starcloset.StarClosetVisionStateTest")
    args("--select-class=RuyiBang.ottPlatform.starcloset.StarClosetPhotoFingerprintTest")
    args("--select-class=RuyiBang.ottPlatform.starcloset.StarClosetDraftDeletionTest")
    args("--select-class=RuyiBang.ottPlatform.starcloset.StarClosetThumbnailGenerationStateTest")
    args("--select-class=RuyiBang.ottPlatform.starcloset.StarClosetSocialCaptionTest")
    args("--select-class=RuyiBang.ottPlatform.starcloset.StarClosetSearchPerformanceTest")
    args("--select-class=RuyiBang.ottPlatform.starcloset.StarClosetRetailerAnalyticsTest")
    args("--select-class=org.ruyibang.configuration.DatabaseEnvironmentPostProcessorTest")
    args("--select-class=RuyiBang.ottPlatform.starcloset.StarClosetAiAllowanceTest")
    args("--select-class=RuyiBang.ottPlatform.starcloset.StarClosetValidationExceptionHandlerTest")
    args("--select-class=RuyiBang.ottPlatform.starcloset.StarClosetOptionalPhotoMetadataTest")
}
