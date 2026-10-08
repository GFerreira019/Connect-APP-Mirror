plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.google.services)
}

android {
    namespace = "com.atgbconnect.app"
    compileSdk = 35

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        applicationId = "com.atgbconnect.app"
        minSdk = 29
        targetSdk = 35
        // Incrementar a cada APK distribuído (o Android recusa atualização com versionCode menor)
        versionCode = 10
        versionName = "1.09"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            // Assina o release com a MESMA chave dos APKs de debug já distribuídos (~/.android/debug.keystore),
            // para o Android aceitar a atualização por cima sem desinstalar. Fazer backup desse arquivo e
            // gerar os APKs sempre com ele: se a chave mudar, todos precisam desinstalar e reinstalar.
            signingConfig = signingConfigs.getByName("debug")

            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}