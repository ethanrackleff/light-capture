plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.light.sdk)
}

android {
    compileSdk = rootProject.ext["compileSdk"] as Int

    // Use the same local signing certificate as Inbox for in-place upgrades.
    // A standalone checkout with no prior install uses Android's debug key.
    val inboxKey = rootProject.file(".signing/inbox-debug.keystore")
    if (inboxKey.isFile) {
        signingConfigs.getByName("debug") {
            storeFile = inboxKey
            storePassword = "android"
            keyAlias = "inboxdebug"
            keyPassword = "android"
            enableV3Signing = true
        }
    }

    defaultConfig {
        ndk.abiFilters.add("arm64-v8a")
        minSdk = rootProject.ext["minSdk"] as Int
        targetSdk = rootProject.ext["targetSdk"] as Int

        manifestPlaceholders["sdkVersion"] = property("sdkVersion") as String
    }

    buildTypes {
        getByName("debug") { isDebuggable = false }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    lint {
        warningsAsErrors = false
        error += "RestrictedApi"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.toVersion(rootProject.ext["jvmTarget"] as String)
        targetCompatibility = JavaVersion.toVersion(rootProject.ext["jvmTarget"] as String)
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(
            org.jetbrains.kotlin.gradle.dsl.JvmTarget.fromTarget(
                rootProject.ext["jvmTarget"] as String
            )
        )
    }
}

dependencies {
    implementation(project(":sdk:client"))
    implementation("com.squareup.okhttp3:okhttp:5.3.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.10.0")
    testImplementation(libs.kotlin.test)
    ksp(libs.androidx.room.compiler)
}


// This is an ARM64 sideload. Never produce an apparently working APK without the model.
tasks.matching { it.name == "preBuild" }.configureEach {
    doFirst {
        for (path in listOf("jniLibs/arm64-v8a/libinbox.so",
            "assets/speech/size.txt", "assets/speech/part-000.bin")) {
            check(project.file("src/main/$path").isFile) { "Run python3 scripts/speech.py in the Inbox root first." }
        }
    }
}
