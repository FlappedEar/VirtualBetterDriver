// Sim samples (iRacing, Assetto Corsa: FBBD-535) as BetterDriver positions and channels (FBBD-492).
dependencies {
    api(project(":iracing"))
    api(project(":assettocorsa"))
    api(libs.betterdriver.recorder)
    api(libs.betterdriver.transfer)
    api(libs.betterdriver.timing)
}

dependencies {
    testImplementation(testFixtures(project(":iracing")))
}
