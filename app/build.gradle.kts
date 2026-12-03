plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val buildNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "pt.sangriaman.relogiovoz"
    compileSdk = 34

    defaultConfig {
        applicationId = "pt.sangriaman.relogiovoz"
        // O relógio corre LineageOS 20 (Android 13 = API 33)
        minSdk = 28
        targetSdk = 33
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
    }

    // Um APK por arquitetura: o Mi Smart Clock (MT8167) só corre 32 bits (armeabi-v7a);
    // o de 64 bits (arm64-v8a) serve só para testar em telemóveis que já não correm 32 bits.
    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a")
            isUniversalApk = false
        }
    }

    signingConfigs {
        // Chave fixa: assim cada nova versão instala por cima da anterior
        create("fixa") {
            storeFile = file("relogio.keystore")
            storePassword = "relogio"
            keyAlias = "relogio"
            keyPassword = "relogio"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("fixa")
        }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("fixa")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        // o librespot (Spotify Connect) é um executável disfarçado de .so: tem de ficar extraído no disco
        jniLibs { useLegacyPackaging = true }
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/*.md",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            )
        }
    }

    testOptions {
        // os testes correm no PC (JVM): chamadas ao Android (ex.: Log) devolvem valores por omissão
        unitTests.isReturnDefaultValues = true
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Reconhecimento de voz offline
    implementation("com.alphacephei:vosk-android:0.3.47@aar")
    implementation("net.java.dev.jna:jna:5.13.0@aar")

    // Rádios e áudio do YouTube
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.4.1")

    // HTTP
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Pesquisa e extração de áudio do YouTube
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.1")

    testImplementation("junit:junit:4.13.2")
}
