// iRacing samples as BetterDriver positions and channels (FBBD-492).
dependencies {
    api(project(":iracing"))
    api(libs.betterdriver.recorder)
    api(libs.betterdriver.transfer)
    api(libs.betterdriver.timing)
}

dependencies {
    testImplementation(testFixtures(project(":iracing")))
}
