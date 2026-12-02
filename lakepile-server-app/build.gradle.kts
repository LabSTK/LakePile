plugins {
    id("lakepile.jvm-application")
}

description = "The LakePile server program and its command-line tool. Not a library."

dependencies {
    implementation(project(":lakepile-server"))
    implementation(project(":lakepile"))
}

application {
    mainClass = "dev.labstk.lakepile.server.app.MainKt"
}
