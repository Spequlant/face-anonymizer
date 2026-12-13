plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.example.faceanonymizer"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.faceanonymizer"
        minSdk = 24
        targetSdk = 35
        versionCode = 17
        versionName = "2.1.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Aplikace je jen česky a anglicky: překlady knihoven do ~80 dalších jazyků se do APK nedávají (od 1.8).
        resourceConfigurations += listOf("cs", "en")
    }

    // Od 2.1: „standard“ = jako dřív (OCR veškerého textu přes Google Play services), „strict“ = bez Play services,
    // ML Kit a Firebase a bez oprávnění INTERNET (SPZ hledá jen vestavěný detektor). Zdroje: src/standard, src/strict.
    flavorDimensions += "privacy"
    productFlavors {
        create("standard") { dimension = "privacy" }
        create("strict") {
            dimension = "privacy"
            versionNameSuffix = "-strict"
        }
    }

    // Debug doručení: nativní knihovny MediaPipe se rozdělí po ABI,
    // aby se arm64 APK vešlo do limitu chatu 25 MB. versionCode je u všech variant stejný.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        debug {
            isMinifyEnabled = false
        }
        // Od 1.8: doručovaný debug build zmenšený přes R8 (minify + shrinkResources). Podepisuje se
        // standardním debug klíčem jako `debug` – žádný release ani vlastní keystore.
        create("debugMinified") {
            initWith(getByName("debug"))
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
                // Od 2.0.1: čitelné stacktrace v Nastavení → Poslední chyba (bez přejmenování, s čísly řádků).
                "proguard-debug-minified.pro",
            )
        }
    }

    // Od 2.0: model SPZ (MediaPipe ObjectDetector, ~5 MB) jen ve zmenšeném debug a v release –
    // nezmenšený debug by přesáhl 25 MB; bez modelu se použije heuristika z 1.9.
    sourceSets {
        getByName("debugMinified").assets.srcDir("src/plateModel/assets")
        getByName("release").assets.srcDir("src/plateModel/assets")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    androidResources {
        noCompress += listOf("task", "tflite")
    }

    // Native .so se v APK komprimují (extractNativeLibs=true). Bez toho je
    // libmediapipe_tasks_jni.so ~16 MB uncompressed a arm64 debug APK přesáhne 25 MB.
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // Volitelné měření detektoru SPZ na vlastních fotkách: ./gradlew testDebugUnitTest -PplateSamples=/cesta
        unitTests.all { test ->
            (project.findProperty("plateSamples") as String?)?.let { test.systemProperty("plateSamples", it) }
        }
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.mediapipe.tasks.vision)
    "standardImplementation"(libs.mlkit.text.recognition)
    // Přímá závislost: MaskStore používá ExifInterface; dřív to tahalo ML Kit, flavor strict bez něj nešel zkompilovat.
    implementation(libs.androidx.exifinterface)
    testImplementation(libs.junit)
}
