plugins {
    id("com.android.application") version "9.5.3"
    id("org.jetbrains.kotlin.android") version "2.4.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21"
}

android {
    namespace = "com.egsc.scheduler"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "com.egsc.scheduler"
        minSdk = 34
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
    }

    // 公开仓库不包含签名密钥：有 keystore/egsc.keystore 时使用它签名，
    // 否则 release 回退到 debug 签名（仅用于自用/测试）。密码可用环境变量覆盖。
    val egscKeystore = rootProject.file("keystore/egsc.keystore")
    signingConfigs {
        if (egscKeystore.exists()) {
            create("egsc") {
                storeFile = egscKeystore
                storePassword = System.getenv("EGSC_STORE_PASSWORD") ?: "android"
                keyAlias = System.getenv("EGSC_KEY_ALIAS") ?: "egsc"
                keyPassword = System.getenv("EGSC_KEY_PASSWORD") ?: "android"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (egscKeystore.exists()) {
                signingConfigs.getByName("egsc")
            } else {
                signingConfigs.getByName("debug")
            }
        }
        debug {
            signingConfig = if (egscKeystore.exists()) {
                signingConfigs.getByName("egsc")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets {
        getByName("main") {
            manifest.srcFile("AndroidManifest.xml")
            java.srcDirs("java")
            res.srcDirs("res")
        }
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/*.version", "glasmio/sfcompose/**")
        jniLibs.useLegacyPackaging = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("io.github.neoruaa.glasmio:glasmio-ui:0.1.7") {
        exclude(group = "io.github.neoruaa.glasmio", module = "glasmio-icons")
    }
    // 精简版 glasmio-icons：仅保留类与图标解析器，剔除 72MB 的 SF Symbols 字体资产（本项目用自定义矢量图标解析器）
    implementation(files("libs/glasmio-icons-0.1.7.aar"))
    implementation("io.github.kyant0:backdrop:2.0.2")
    implementation("io.github.kyant0:shapes:1.2.1")
    implementation("org.jetbrains.compose.foundation:foundation:1.13.0")
    implementation("org.jetbrains.compose.ui:ui:1.13.0")
    implementation("org.jetbrains.compose.animation:animation:1.13.0")
    implementation("androidx.activity:activity-compose:1.13.1")
}
