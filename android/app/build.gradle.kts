plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.joongwon.strum"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.joongwon.strum"
        minSdk = 28
        targetSdk = 35
        versionCode = 19
        versionName = "0.6.3"
    }
    buildTypes {
        release {
            applicationIdSuffix = ".prototype"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies { testImplementation("junit:junit:4.13.2") }

// Run production DSP on an exported session with no device or Android runtime.
tasks.register<JavaExec>("replaySession") {
    dependsOn("compileDebugUnitTestKotlin")
    classpath = files(layout.buildDirectory.dir("tmp/kotlin-classes/debugUnitTest"),
        layout.buildDirectory.dir("tmp/kotlin-classes/debug")) + configurations.getByName("debugUnitTestRuntimeClasspath")
    mainClass.set("com.joongwon.strum.dsp.ReplaySession")
    doFirst {
        args(providers.gradleProperty("sessionDir").get(), providers.gradleProperty("replayOutput").get(),
            providers.gradleProperty("replayTones").getOrElse("16"), providers.gradleProperty("replayTemperature").getOrElse("20"),
            providers.gradleProperty("replayGeometry").getOrElse("none"), providers.gradleProperty("replayMapping").getOrElse("false"), providers.gradleProperty("replayOneDChannel").getOrElse("none"))
    }
}
