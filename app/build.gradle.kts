plugins { id("com.android.application") version "9.5.3" }

android {
    namespace = "com.fen.loid"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.fen.loid"
        minSdk = 24
        targetSdk = 36
        // CI passes -Pversion=X.Y.Z from the tag
        val parts = (findProperty("version") as? String)?.takeIf { Regex("\\d+\\.\\d+\\.\\d+").matches(it) } ?: "5.0.0"
        val (major, minor, patch) = parts.split(".").map(String::toInt)
        versionName = parts
        versionCode = major * 10000 + minor * 100 + patch
        buildConfigField("boolean", "DRY_RUN", "false")
    }

    signingConfigs {
        create("release") {
            storeFile = rootProject.file("feener.keystore")
            keyAlias = "streaksaver"
            val password = System.getenv("ANDROID_SIGNING_PASSWORD")?.trim()   // a secret saved with a trailing newline
            storePassword = password
            keyPassword = password
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (rootProject.file("feener.keystore").exists()) signingConfig = signingConfigs.getByName("release")
        }
        // Same optimised code as release, but it installs beside the real app and never presses send.
        create("bench") {
            initWith(getByName("release"))
            applicationIdSuffix = ".bench"
            buildConfigField("boolean", "DRY_RUN", "true")
        }
    }

    buildFeatures { buildConfig = true }
    lint { fatal += "NewApi" }   // so a release build fails on anything Android 7 does not have
    dependenciesInfo { includeInApk = false }
    packaging { resources.excludes += setOf("META-INF/**", "kotlin/**", "**/*.kotlin_builtins", "DebugProbesKt.bin") }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}
