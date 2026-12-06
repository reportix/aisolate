plugins {
    java
    alias(libs.plugins.spring.boot)
}

dependencies {
    implementation(platform(libs.spring.boot.bom))
    implementation(project(":libs:audit-report"))
    implementation(project(":libs:config"))
    implementation(project(":libs:identity"))
    implementation(project(":libs:plugins"))
    implementation(project(":libs:sdk"))

    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation(libs.fabric8.client)
    // A Python artifact's manifest, checked against docs/python-artifact.schema.json
    implementation(libs.json.schema.validator)
    // The audit export's PDF; Apache-2.0, as every dependency's licence must be permissive
    implementation(libs.pdfbox)
    // The aws-kms key service: KMS's synchronous client on the Apache 4 client, which
    // AwsKmsKeyService builds with its timeouts. The SDK's Netty client serves only the async
    // client, which the backend never uses, and its Apache 5 client would ship unused beside the
    // Apache 4 one.
    implementation(platform(libs.awssdk.bom))
    implementation("software.amazon.awssdk:kms") {
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
        exclude(group = "software.amazon.awssdk", module = "apache5-client")
    }
    implementation("software.amazon.awssdk:apache-client")
    // The default credentials chain loads STS by reflection for web identity (IRSA); without it the
    // chain passes over web identity, and the cause shows only in the last source's refusal.
    runtimeOnly("software.amazon.awssdk:sts") {
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
        exclude(group = "software.amazon.awssdk", module = "apache5-client")
    }
    runtimeOnly("org.postgresql:postgresql")
    // /actuator/prometheus, for the scraper the chart's NetworkPolicy rule admits
    runtimeOnly("io.micrometer:micrometer-registry-prometheus")

    testImplementation(testFixtures(project(":libs:plugins")))
    testImplementation(testFixtures(project(":libs:identity")))
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    // The KMS emulator the key service's contract test runs against, in a GenericContainer
    testImplementation("org.testcontainers:testcontainers")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.springframework.security:spring-security-test")
    testImplementation(libs.archunit.junit5)
    testImplementation(libs.fabric8.server.mock)
}

tasks.withType<Test>().configureEach {
    systemProperty("aisolate.docker.dir", rootProject.file("docker").absolutePath)
}

// The 50 MB artifact in a JVM of its own whose heap cannot hold it twice (a fetch buffered whole
// fails it with an OutOfMemoryError), so it proves the streaming.
val largeArtifactTest by tasks.registering(Test::class) {
    description = "Deploys and fetches a 50 MB artifact in a small heap."
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("large-artifact") }
    maxHeapSize = "128m"
}
tasks.named<Test>("test") {
    useJUnitPlatform { excludeTags("large-artifact") }
    // The suite's cached Spring contexts outgrow the default 512 MB: the worker thrashes instead of exiting.
    maxHeapSize = "1g"
}
tasks.named("check") { dependsOn(largeArtifactTest) }

// The manifest's schema has one home, docs/: the deploy reads that file.
tasks.named<ProcessResources>("processResources") {
    from(rootProject.file("docs/python-artifact.schema.json"))
}

// One stable name for the image build (Dockerfile COPY).
tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    archiveFileName.set("backend.jar")
}
