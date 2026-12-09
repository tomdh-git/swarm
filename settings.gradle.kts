rootProject.name = "swarm"

// The general-purpose parts live in libraries/: they know nothing about swarm, and each builds its own jar.
fun library(name: String) {
    include("toolkit-$name")
    project(":toolkit-$name").projectDir = file("libraries/$name")
}

library("json")
library("text")
library("files")
library("process")
library("events")
library("sqlite")
library("http")
library("mcp")
