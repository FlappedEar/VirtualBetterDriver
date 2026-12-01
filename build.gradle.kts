plugins {
    alias(libs.plugins.kotlin.jvm) apply false
}

subprojects {
    apply(plugin = "org.jetbrains.kotlin.jvm")
    extensions.configure<org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension> {
        // The same JDK as BetterDriver's core.
        jvmToolchain(17)
    }
    dependencies {
        "testImplementation"(platform(rootProject.libs.junit5.bom))
        "testImplementation"(rootProject.libs.junit5.jupiter)
        "testImplementation"(kotlin("test"))
        "testRuntimeOnly"(rootProject.libs.junit5.launcher)
    }
    tasks.withType<Test>().configureEach { useJUnitPlatform() }
}
