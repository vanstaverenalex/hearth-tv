plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val runNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "com.vanstaveren.hearthtv"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.vanstaveren.hearthtv"
        minSdk = 25 // Fire OS 6 and newer
        targetSdk = 34
        versionCode = runNumber
        versionName = "2.0.$runNumber"
    }

    signingConfigs {
        create("release") {
            // Kept in the repo so every build installs over the last one (sideload-only app).
            storeFile = file("../keystore/hearth-tv.jks")
            storePassword = rootProject.file("keystore/password.txt").readText().trim()
            keyAlias = "hearth"
            keyPassword = rootProject.file("keystore/password.txt").readText().trim()
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isReturnDefaultValues = true; unitTests.all { it.testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL } } }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
