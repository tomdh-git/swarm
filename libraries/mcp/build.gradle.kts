description = "A Model Context Protocol tool server over stdio, with a DSL for declaring tools."

dependencies {
    api(project(":toolkit-json"))
    implementation(project(":toolkit-text"))
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
}
