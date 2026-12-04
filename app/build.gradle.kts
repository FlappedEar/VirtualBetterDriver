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

// Share BetterDriver's typefaces with the desktop UI, including their distribution license.
tasks.processResources {
    from(rootProject.file("betterdriver/core-ui/src/main/res/font")) {
        include("inter_regular.ttf", "inter_semibold.ttf", "saira_semi_condensed_bold.ttf")
        into("fonts")
    }
    from(rootProject.file("betterdriver/core-ui/FONTS-OFL.txt")) { into("fonts") }
}
