plugins {
    id("lakepile.jvm-library")
    id("lakepile.publish")
}

description = "The LakePile server routes, to mount in a Ktor application."

dependencies {
    api(project(":lakepile-core"))
}
