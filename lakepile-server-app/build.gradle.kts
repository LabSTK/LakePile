plugins {
    id("lakepile.jvm-application")
}

dependencies {
    implementation(project(":lakepile-server"))
    implementation(project(":lakepile"))
}

application {
    mainClass = "dev.labstk.lakepile.server.app.MainKt"
}
