// iRacing samples as BetterDriver positions and channels (FBBD-492).
dependencies {
    api(project(":iracing"))
    api(libs.betterdriver.recorder)
    api(libs.betterdriver.transfer)
}

dependencies {
    testImplementation(testFixtures(project(":iracing")))
}
