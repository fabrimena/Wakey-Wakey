// Protocolo compartido por la app y el relay: mensajes, vinculación (SRP-6a) y utilidades de red.
// Debe coincidir con la PC (pc/src/WakeyWakey.Core/Protocol y Pairing).
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.fabrimena.wakeywakey.protocol"
    compileSdk = 35

    defaultConfig {
        // El relay corre en celulares viejos: Android 7.1 como mínimo.
        minSdk = 25
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    api(libs.bouncycastle.bcprov)

    testImplementation(libs.junit)
    // org.json real para las pruebas en la JVM (el de android.jar es solo una interfaz vacía).
    testImplementation(libs.org.json)
}
