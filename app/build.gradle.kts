// The Windows app (FBBD-494): a window over the live coach, as in the GUI mock-up.
plugins {
    application
}

dependencies {
    implementation(project(":coach"))
    implementation(project(":iracing"))
    implementation(libs.flatlaf)
}

application {
    mainClass.set("com.flappedear.vbd.app.MainKt")
    applicationName = "VirtualBetterDriver"
}
