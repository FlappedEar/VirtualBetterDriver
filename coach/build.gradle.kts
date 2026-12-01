// The live coach on iRacing (FBBD-493): sim sessions recorded as BetterDriver sessions, coached by
// BetterDriver's own coach, said with a Windows voice.
dependencies {
    api(project(":bridge"))
    api(libs.betterdriver.coach)
    // The lap analysis makes the track's corner identity (FBBD-503).
    implementation(libs.betterdriver.analysis)
    testImplementation(testFixtures(project(":iracing")))
}
