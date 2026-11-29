plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.example.siftai"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.siftai"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.appcompat)
    implementation(libs.material)
    implementation(libs.activity)
    implementation(libs.constraintlayout)
    testImplementation(libs.junit)
    androidTestImplementation(libs.ext.junit)
    androidTestImplementation(libs.espresso.core)
    
    // 图表库（已有的）
    implementation("com.github.PhilJay:MPAndroidChart:v3.1.0")
    
    // MQTT 通讯库（新添加的，用于和 ESP32 通讯）
    implementation("org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5")
}
