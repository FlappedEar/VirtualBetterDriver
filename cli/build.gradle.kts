plugins {
    application
}

dependencies {
    implementation(project(":bridge"))
}

application {
    mainClass.set("com.flappedear.vbd.cli.MainKt")
    applicationName = "vbd"
}
