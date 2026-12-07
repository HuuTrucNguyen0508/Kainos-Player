plugins {
    id("kainos.kmp.library")
}

kotlin {
    androidLibrary {
        withHostTestBuilder {}.configure { isIncludeAndroidResources = true; isReturnDefaultValues = true }
    }
    sourceSets {
        getByName("androidHostTest").dependencies {
            implementation(libs.androidx.test.core)
            implementation(libs.robolectric)
            implementation(libs.junit)
        }
        commonMain.dependencies {
            api(project(":core:model"))
        }
        androidMain.dependencies {
            implementation(libs.androidx.media3.exoplayer)
            implementation(libs.androidx.media3.session)
            implementation(libs.androidx.media3.datasource.okhttp)
            implementation(libs.okhttp)
        }
        jvmMain.dependencies {
            implementation(libs.dbus.java.core)
            implementation(libs.dbus.java.transport.native.unixsocket)
        }
    }
}

// Native gapless checks must rerun when their opt-in settings change.
tasks.named<Test>("jvmTest") {
    val stress = providers.environmentVariable("KAINOS_GAPLESS_STRESS").getOrElse("0")
    inputs.property("gaplessStress", stress)
    environment("KAINOS_GAPLESS_STRESS", stress)

    val pcmDirectory = providers.environmentVariable("KAINOS_GAPLESS_PCM").orNull
    inputs.property("gaplessPcmDirectory", pcmDirectory.orEmpty())
    if (pcmDirectory != null) environment("KAINOS_GAPLESS_PCM", pcmDirectory)
}
