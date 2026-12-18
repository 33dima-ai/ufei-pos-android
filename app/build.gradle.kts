plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "ru.ufei.pos"
    compileSdk = 34

    defaultConfig {
        applicationId = "ru.ufei.pos"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.4.6"
    }
    signingConfigs {
        create("release") {
            storeFile = file("release.keystore")
            storePassword = System.getenv("KEYSTORE_PASS") ?: "ufei2026pos"
            keyAlias = "ufeipos"
            keyPassword = System.getenv("KEYSTORE_PASS") ?: "ufei2026pos"
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    flavorDimensions += "role"
    productFlavors {
        create("cashier") {
            dimension = "role"
            applicationIdSuffix = ".cashier"
            resValue("string", "app_name", "Ufei POS: Касса")
            buildConfigField("String", "APP_ROLE", "\"pos\"")
            buildConfigField("boolean", "IS_MASTER", "true")
            buildConfigField("boolean", "HAS_CHAT", "true")
        }
        create("kitchen") {
            dimension = "role"
            applicationIdSuffix = ".kitchen"
            resValue("string", "app_name", "Ufei POS: Кухня")
            buildConfigField("String", "APP_ROLE", "\"kitchen\"")
            buildConfigField("boolean", "IS_MASTER", "false")
            buildConfigField("boolean", "HAS_CHAT", "true")
        }
        create("queue") {
            dimension = "role"
            applicationIdSuffix = ".queue"
            resValue("string", "app_name", "Ufei POS: Очередь")
            buildConfigField("String", "APP_ROLE", "\"queue\"")
            buildConfigField("boolean", "IS_MASTER", "false")
            buildConfigField("boolean", "HAS_CHAT", "false")
        }
        create("client") {
            dimension = "role"
            applicationIdSuffix = ".client"
            resValue("string", "app_name", "Ufei Food: Меню")
            buildConfigField("String", "APP_ROLE", "\"app\"")
            buildConfigField("boolean", "IS_MASTER", "false")
            buildConfigField("boolean", "HAS_CHAT", "false")
        }
        create("courier") {
            dimension = "role"
            applicationIdSuffix = ".courier"
            resValue("string", "app_name", "Ufei POS: Курьер")
            buildConfigField("String", "APP_ROLE", "\"courier\"")
            buildConfigField("boolean", "IS_MASTER", "false")
            buildConfigField("boolean", "HAS_CHAT", "true")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1,INDEX.LIST,io.netty.versions.properties}"
        }
    }
}

dependencies {
implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.webkit:webkit:1.11.0")

    val ktorVersion = "2.3.12"
    implementation("io.ktor:ktor-server-core-jvm:$ktorVersion")
    implementation("io.ktor:ktor-server-cio-jvm:$ktorVersion")
    implementation("io.ktor:ktor-server-cors-jvm:$ktorVersion")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}
