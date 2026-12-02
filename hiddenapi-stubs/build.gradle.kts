plugins {
    id("com.android.library")
}

android {
    namespace = "com.ireddragonicy.gamespace.hiddenapi"
    compileSdk = 36

    defaultConfig {
        minSdk = 34
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
