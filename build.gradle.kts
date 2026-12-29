import net.ltgt.gradle.errorprone.errorprone

plugins {
    java
    application
    id("org.springframework.boot") version "4.2.1"
    id("net.ltgt.errorprone") version "5.2.0"
    id("info.solidsoft.pitest") version "1.19.0"
}

group = "com.fintech.payments"
version = providers.gradleProperty("release").getOrElse("dev")

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
}

/** Tests against real Spanner (emulator), Postgres, and Formance containers. Needs Docker. */
val integrationTest: SourceSet by sourceSets.creating {
    compileClasspath += sourceSets.main.get().output + sourceSets.test.get().output
    runtimeClasspath += sourceSets.main.get().output + sourceSets.test.get().output
}
configurations[integrationTest.implementationConfigurationName].extendsFrom(configurations.testImplementation.get())
configurations[integrationTest.runtimeOnlyConfigurationName].extendsFrom(configurations.testRuntimeOnly.get())

/** Load runs. They print a report and are not part of any test task. */
val loadTest: SourceSet by sourceSets.creating {
    compileClasspath += integrationTest.output + integrationTest.compileClasspath
    runtimeClasspath += integrationTest.output + integrationTest.runtimeClasspath
}

dependencies {
    implementation(platform("org.springframework.boot:spring-boot-dependencies:4.2.1"))
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    runtimeOnly("io.micrometer:micrometer-registry-prometheus")
    implementation("com.google.cloud:google-cloud-spanner:6.131.0")
    errorprone("com.google.errorprone:error_prone_core:2.45.0")
    errorprone("com.google.guava:guava:33.8.0-jre") // the one it brings has a known vulnerability
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("com.tngtech.archunit:archunit-junit5:1.5.1")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    "integrationTestImplementation"("org.testcontainers:testcontainers-junit-jupiter")
    "integrationTestImplementation"("org.testcontainers:testcontainers-postgresql")
    "integrationTestImplementation"("org.testcontainers:testcontainers-gcloud")
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "failed", "skipped")
    }
}

// The Dockerfile copies it by this name, whatever the version is.
tasks.bootJar { archiveFileName.set("payments.jar") }

tasks.register<Test>("integrationTest") {
    description = "Runs the tests that need Docker."
    group = "verification"
    testClassesDirs = integrationTest.output.classesDirs
    classpath = integrationTest.runtimeClasspath
    useJUnitPlatform()
    // Each fork has containers of its own. More than three would only wait for each other's start.
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 4).coerceIn(1, 3)
    shouldRunAfter(tasks.test)
    // They depend on Docker and containers, which Gradle cannot see, so an earlier result proves nothing.
    outputs.upToDateWhen { false }
    outputs.cacheIf { false }
    testLogging {
        events("passed", "failed", "skipped")
    }
}

// Nothing else compiles it, so a change elsewhere could break it unseen.
tasks.check { dependsOn(tasks.named(loadTest.classesTaskName)) }

tasks.register<JavaExec>("loadTest") {
    description = "Runs a load scenario, for example -Pscenario=ledger. See the README."
    group = "verification"
    classpath = loadTest.runtimeClasspath
    mainClass.set("com.fintech.payments.load.LoadTest")
    listOf("scenario", "rates", "seconds", "permits", "relay", "accounts", "providerMs", "ledgerMs", "dbReadMs", "dbCommitMs")
        .forEach { option -> providers.gradleProperty(option).orNull?.let { systemProperty(option, it) } }
}

tasks.withType<Test>().configureEach {
    // How many random payment histories per block; the nightly run plays far more than a normal one.
    providers.gradleProperty("histories").orNull?.let { systemProperty("payments.test.histories", it) }
    systemProperty("junit.jupiter.execution.parallel.enabled", true) // only for tests that ask for it
    // A test that hangs fails by name instead of stopping the build.
    systemProperty("junit.jupiter.execution.timeout.default", if (providers.gradleProperty("histories").isPresent) "30m" else "60s")
    systemProperty("junit.jupiter.execution.timeout.thread.mode.default", "SEPARATE_THREAD")
    // Tests read these directly, so a change to them must run the tests again.
    inputs.dir("schema").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir("ops").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file("README.md").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir("src").withPathSensitivity(PathSensitivity.RELATIVE)
    afterSuite(KotlinClosure2<TestDescriptor, TestResult, Unit>({ suite, result ->
        if (suite.parent == null) {
            println("${result.testCount} tests: ${result.successfulTestCount} passed, " +
                    "${result.failedTestCount} failed, ${result.skippedTestCount} skipped")
        }
    }))
}

application {
    mainClass.set("com.fintech.payments.bootstrap.PaymentsApplication")
}

tasks.named<org.springframework.boot.gradle.tasks.run.BootRun>("bootRun") {
    systemProperty("payments.demo.run", "true")
}

/** The migrations travel in the jar, with a list of them, so a release brings the schema it needs. */
val migrationIndex by tasks.registering {
    val files = fileTree("schema/spanner/migrations") { include("V*.sql") }
    val index = layout.buildDirectory.file("migrations/index.txt")
    inputs.files(files)
    outputs.file(index)
    doLast { index.get().asFile.writeText(files.files.map { it.name }.sorted().joinToString("\n")) }
}

tasks.processResources {
    from("schema/spanner/migrations") { include("V*.sql"); into("db/spanner") }
    from(migrationIndex) { into("db/spanner") }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.add("-parameters")
    options.errorprone {
        // Style only: how Javadoc starts, and whether a constant is used once.
        disable("MissingSummary", "InlineFormatString", "StringSplitter")
        // Tests get the errors, not the advice.
        disableAllWarnings = name != "compileJava"
    }
}

tasks.compileJava {
    options.compilerArgs.addAll(listOf("-Xlint:deprecation,unchecked,rawtypes,fallthrough,removal", "-Werror"))
}

/** gradle.lockfile holds the exact versions. After changing a dependency: ./gradlew dependencies --write-locks */
dependencyLocking {
    lockAllConfigurations()
    lockMode = LockMode.STRICT
}

tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

// Plants bugs in the payment logic and reports those that no test notices. Takes minutes, so it runs at night.
pitest {
    pitestVersion.set("1.31.1")
    junit5PluginVersion.set("1.2.3")
    targetClasses.set(listOf("outbound.domain", "outbound.app", "inbound.domain", "inbound.app", "runtime")
        .map { "com.fintech.payments.$it.*" } + "com.fintech.payments.roles.LedgerCheck")
    targetTests.set(listOf("com.fintech.payments.*"))
    // They start Spring or replay hundreds of payments, once per planted bug.
    excludedTestClasses.set(listOf("RandomPaymentsTest", "*Web*", "Spring*", "SettingsTest", "Documented*", "DeploymentTest",
        "RepositoryHygieneTest", "Architecture*").map { "com.fintech.payments.$it" })
    threads.set(Runtime.getRuntime().availableProcessors().coerceAtMost(8))
    // The lowest share of planted bugs the tests may catch. Raise it when they catch more.
    mutationThreshold.set(80)
}
