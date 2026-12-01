// iRacing's irsdk data: .ibt files and live shared memory (FBBD-490, FBBD-491). No BetterDriver code here.
plugins {
    `java-test-fixtures`
}

dependencies {
    implementation(libs.jna.platform)
}
