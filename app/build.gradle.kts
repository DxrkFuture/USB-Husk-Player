import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    id("com.google.devtools.ksp")
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.isFile) {
        FileInputStream(keystorePropsFile).use { load(it) }
    }
}

fun signingProp(propKey: String, envKey: String): String? =
    keystoreProps.getProperty(propKey)?.takeIf { it.isNotBlank() }
        ?: System.getenv(envKey)?.takeIf { it.isNotBlank() }

android {
    namespace = "com.dxrkfuture.usbhuskplayer"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.dxrkfuture.usbhuskplayer"
        minSdk = 26
        targetSdk = 34
        versionCode = 30
        versionName = "1.2.4"

        // НАСТРОЙКИ ДЛЯ НАТИВНОГО КОДА
        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++14"
                arguments += "-DANDROID_STL=c++_shared"
            }
        }

        ndk {
            // Указываем архитектуры
            abiFilters += "arm64-v8a"
            abiFilters += "armeabi-v7a"
            abiFilters += "x86"
            abiFilters += "x86_64"
            debugSymbolLevel = "SYMBOL_TABLE"
        }
    }

    splits {
        abi {
            isEnable = true // Включает разделение по архитектурам
            reset() // Очищает список по умолчанию
            include("arm64-v8a", "armeabi-v7a", "x86", "x86_64") // Что собираем
            isUniversalApk = true // Создать также один "жирный" APK со всеми либами
        }
    }

    bundle {
        language {
            enableSplit = false
        }
    }

    signingConfigs {
        create("release") {
            val storePath = signingProp("storeFile", "ANDROID_KEYSTORE_FILE")
            if (storePath != null) {
                storeFile = rootProject.file(storePath)
            }
            storePassword = signingProp("storePassword", "ANDROID_KEYSTORE_PASSWORD")
            keyAlias = signingProp("keyAlias", "ANDROID_KEY_ALIAS")
            keyPassword = signingProp("keyPassword", "ANDROID_KEY_PASSWORD")
            enableV1Signing = true
            enableV2Signing = true
        }
    }

    buildTypes {
        debug {
            // Можно прокинуть флаг в код, чтобы менять логику (например, показывать кнопку "сообщить о баге")
            buildConfigField("boolean", "IS_BETA", "true")

        }
        release {
            // 1. Включает R8 (Minification). Удаляет неиспользуемый код и обфусцирует его.
            isMinifyEnabled = true

            // 2. Удаляет неиспользуемые ресурсы (картинки, строки, XML), которые не вызываются в коде.
            isShrinkResources = true

            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (signingProp("storeFile", "ANDROID_KEYSTORE_FILE") != null) {
                signingConfig = signingConfigs.getByName("release")
            }

            // Можно прокинуть флаг в код, чтобы менять логику (например, показывать кнопку "сообщить о баге")
            buildConfigField("boolean", "IS_BETA", "false")
        }

        create("beta") {
            // Копируем все настройки из release (minify, shrinkResources и т.д.)
            initWith(getByName("release"))

            // Добавляем суффикс к ID приложения, чтобы вышло com.dxrkfuture.usbhuskplayer.beta
            // Это позволит держать на телефоне и релиз, и бету одновременно
            applicationIdSuffix = ".beta"

            // Можно добавить суффикс к версии, чтобы в приложении было видно "1.3-beta"
            versionNameSuffix = "-beta"

            // Можно прокинуть флаг в код, чтобы менять логику (например, показывать кнопку "сообщить о баге")
            buildConfigField("boolean", "IS_BETA", "true")
        }
    }

    // КОНФИГУРАЦИЯ СБОРКИ НАТИВНОГО КОДА
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // УБЕДИТЕСЬ, ЧТО JNI LIBRARIES ВКЛЮЧЕНЫ
    val changelogAssetsDir = layout.buildDirectory.dir("generated/changelogAssets")
    sourceSets {
        getByName("main") {
            jniLibs.srcDirs("src/main/jniLibs")
            assets.srcDir(changelogAssetsDir)
        }
    }

    // Указываем версию NDK
    ndkVersion = "27.0.12077973"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }


    lint {
        disable.add("NullSafeMutableLiveData")
    }

    // Помещаем этот блок ВНУТРИ android { ... }
    applicationVariants.all {
        val variant = this
        variant.outputs.forEach { output ->
            // В Kotlin DSL для AGP 8.x+ используем .filters
            val abiFilter = output.filters.find { it.filterType == "ABI" }?.identifier
            val abi = abiFilter ?: "universal"

            // Формируем имя: usb_husk_audioplayer-arm64-v8a-1.3.apk
            val newName = "usb_husk_audioplayer-$abi-${variant.versionName}.apk"

            // Устанавливаем новое имя
            (output as com.android.build.gradle.internal.api.ApkVariantOutputImpl).outputFileName = newName
        }
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)

    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.ui.tooling.preview)
    // runtime navigation — ок, но не тяни compose 2.10
    implementation(libs.androidx.navigation.runtime.android)
    implementation(libs.androidx.appcompat)
    androidTestImplementation(libs.androidx.junit.ktx)
    androidTestImplementation(libs.androidx.monitor)
    androidTestImplementation(libs.junit.junit)

    testImplementation("junit:junit:4.13.2")

    debugImplementation(libs.androidx.ui.tooling)

    implementation(libs.androidx.documentfile)

    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)
    implementation("androidx.compose.material:material-icons-extended")
    implementation("com.google.code.gson:gson:2.10.1")
    implementation("androidx.media:media:1.7.0")
    implementation(libs.okhttp)
    implementation(libs.commons.net)

    // 2.10.0 требует compileSdk 37 + AGP 9.1 — у тебя 35 / 8.7.2
    // 2.8.5 работает с compileSdk 34–35 и AGP 8.7
    implementation("androidx.navigation:navigation-compose:2.8.5")
}

val syncChangelogAsset by tasks.registering(Copy::class) {
    from(rootProject.file("CHANGELOG.md"))
    into(layout.buildDirectory.dir("generated/changelogAssets"))
}

tasks.matching {
    it.name == "preBuild" || (it.name.startsWith("merge") && it.name.endsWith("Assets"))
}.configureEach {
    dependsOn(syncChangelogAsset)
}