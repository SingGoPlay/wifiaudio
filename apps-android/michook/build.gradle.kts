plugins {
    id("com.android.application")
}

android {
    namespace = "com.wifiaudio.michook"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "com.wifiaudio.michook"
        minSdk = 26
        targetSdk = 36
        versionCode = 427
        versionName = "4.27"
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

dependencies {
    // Xposed / LSPosed 提供的编译期接口（运行时不打包）
    compileOnly(files("libs/xposed-api-82.jar"))
}
