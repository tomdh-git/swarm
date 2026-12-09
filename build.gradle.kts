plugins {
    kotlin("jvm") version "2.0.21"
    kotlin("plugin.serialization") version "2.0.21"
    application
}

allprojects {
    repositories { mavenCentral() }
}

subprojects {
    apply(plugin = "org.jetbrains.kotlin.jvm")
    configure<org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension> { jvmToolchain(17) }
}

dependencies {
    implementation(project(":toolkit-json"))
    implementation(project(":toolkit-text"))
    implementation(project(":toolkit-files"))
    implementation(project(":toolkit-process"))
    implementation(project(":toolkit-events"))
    implementation(project(":toolkit-sqlite"))
    implementation(project(":toolkit-http"))
    implementation(project(":toolkit-mcp"))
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
