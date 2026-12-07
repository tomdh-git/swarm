plugins {
    kotlin("jvm") version "2.0.21"
    kotlin("plugin.serialization") version "2.0.21"
    application
}

repositories { mavenCentral() }

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.xerial:sqlite-jdbc:3.46.1.3")
    implementation("org.slf4j:slf4j-nop:2.0.16")
}

kotlin { jvmToolchain(17) }

application {
    mainClass.set("swarm.MainKt")
    applicationName = "swarm"
}

// A copy of the program for the MCP server that Claude Code starts. A running Java program locks its jars on Windows,
// so the daemon runs from build/install and Claude from build/mcp: rebuilding one does not need the other stopped.
tasks.register<Sync>("installMcp") {
    group = "distribution"
    description = "Copies the program to build/mcp, where the registered MCP server runs from."
    from(tasks.jar, configurations.runtimeClasspath)
    into(layout.buildDirectory.dir("mcp/lib"))
}

// the checks are plain programs in src/test: no test library to download
val checks = tasks.register<JavaExec>("checks") {
    dependsOn("testClasses")
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("swarm.ChecksKt")
}
tasks.named("check") { dependsOn(checks) }
