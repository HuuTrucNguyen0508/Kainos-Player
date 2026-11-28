plugins {
    id("kainos.kmp.library")
}

kotlin {
    sourceSets {
        androidMain { kotlin.srcDir("src/jvmAndroidMain/kotlin") }
        jvmMain { kotlin.srcDir("src/jvmAndroidMain/kotlin") }

        androidMain.dependencies {
            implementation(libs.androidx.core)
        }
    }
}
