plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// هر Build در GitHub Actions شماره‌ی بالاتری دارد؛ اندروید فقط نسخه‌ی بالاتر را روی قبلی نصب می‌کند
val appVersionCode = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1

android {
    namespace = "com.mangatranslator.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.mangatranslator.app"
        minSdk = 26
        targetSdk = 34
        versionCode = appVersionCode
        versionName = "1.0.$appVersionCode"
    }

    // امضای ثابت: همه‌ی Buildها با یک کلید امضا می‌شوند، پس نسخه‌ی جدید بدون حذف نسخه‌ی قبلی روی آن نصب می‌شود
    // (بدون این، GitHub Actions هر بار یک کلید debug تصادفی می‌سازد و اندروید به‌روزرسانی را رد می‌کند)
    signingConfigs {
        create("fixed") {
            storeFile = file("mt-signing.jks")
            storePassword = "mtsigning"
            keyAlias = "mt"
            keyPassword = "mtsigning"
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("fixed")
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            signingConfig = signingConfigs.getByName("fixed")
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    // Core / Compose
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.4")
    implementation("androidx.activity:activity-compose:1.9.1")
    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.navigation:navigation-compose:2.7.7")

    // ML Kit - OCR (Latin + CJK scripts, needed for manga/manhwa/manhua)
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
    implementation("com.google.mlkit:text-recognition-japanese:16.0.1")
    implementation("com.google.mlkit:text-recognition-korean:16.0.1")

    // HTTP client for MyMemory (shared instance, Keep-Alive + HTTP/2)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // WebView extras (drop the X-Requested-With header that some sites block)
    implementation("androidx.webkit:webkit:1.11.0")

    // Coroutines (play-services variant adds Task.await() used for ML Kit calls)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")

    implementation("org.json:json:20240303")

    // DataStore for settings/preferences
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
