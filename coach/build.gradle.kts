// The live coach on iRacing (FBBD-493): sim sessions recorded as BetterDriver sessions, coached by
// BetterDriver's own coach, said with a Windows voice.
dependencies {
    api(project(":bridge"))
    api(libs.betterdriver.coach)
    // The post-session analysis and the VBO export, as the phone has them (FBBD-506);
    // it also makes the track's corner identity (FBBD-503).
    api(libs.betterdriver.analysis)
    testImplementation(testFixtures(project(":iracing")))
}
