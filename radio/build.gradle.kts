plugins {
    id("kainos.kmp.library")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":core:model"))
            api(project(":core:playback"))
            api(libs.ktor.client.core)
        }
        jvmTest.dependencies {
            implementation(libs.ktor.client.cio)
        }
    }
}
