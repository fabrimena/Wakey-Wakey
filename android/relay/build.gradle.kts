plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// La firma de release se configura con variables de entorno, igual que la app (ver docs/flujo-de-trabajo.md).
val releaseKeystorePath: String? = System.getenv("SIGNING_KEYSTORE_PATH")

// Nodo de Tailscale (tsnet) compilado con gomobile desde android/tailnet. No se versiona: lo genera
// android/tailnet/build-aar.sh (y la integración continua antes de compilar).
val tailnetAar = file("libs/tailnet.aar")
if (!tailnetAar.exists()) {
    logger.warn("Falta relay/libs/tailnet.aar: genéralo con android/tailnet/build-aar.sh")
}

android {
    namespace = "com.fabrimena.wakeywakey.relay"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.fabrimena.wakeywakey.relay"
        // Android 7.1: el relay está pensado para un celular viejo que se queda en la casa.
        minSdk = 25
        targetSdk = 35
        versionCode = providers.gradleProperty("wakey.versionCode").get().toInt()
        versionName = providers.gradleProperty("wakey.versionName").get()
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }
    }

    signingConfigs {
        releaseKeystorePath?.let { path ->
            create("release") {
                storeFile = file(path)
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            // x86_64 para probar en el emulador.
            ndk {
                abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86_64")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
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

    packaging {
        // El nodo de Tailscale pesa ~18 MB por arquitectura: comprimido, el APK baja a menos de la mitad.
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            // Las licencias de BouncyCastle (repetidas en sus tres jars) van en assets/licencias.txt.
            excludes += "/META-INF/LICENSE.md"
            excludes += "/META-INF/NOTICE.md"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(project(":protocol"))
    implementation(files(tailnetAar))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)

    // TLS 1.3 en Android 7 (el sistema solo trae hasta TLS 1.2).
    implementation(libs.conscrypt.android)
    // Certificado autofirmado del relay.
    implementation(libs.bouncycastle.bcpkix)
    // Código QR para autorizar el relay en Tailscale desde otro celular.
    implementation(libs.zxing.core)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}
