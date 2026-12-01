plugins {
    application
}

dependencies {
    implementation(project(":coach"))
}

application {
    mainClass.set("com.flappedear.vbd.cli.MainKt")
    applicationName = "vbd"
}
