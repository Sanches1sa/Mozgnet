// gate — «Star Gate» в стиле приложения Яндекс Алисы: устройства, добавление по коду, диалог с голосом.
// Тонкий клиент: ничего не считает, всё делает облако neuro12-cloud (>= 3.352).
plugins { id("com.android.application") }

val runNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
val cloudVer = rootProject.file("cloud/VERSION").takeIf { it.exists() }?.readText()?.trim() ?: "?"

android {
    namespace = "ru.mozgnet.gate"
    compileSdk = 35
    defaultConfig {
        applicationId = "ru.mozgnet.gate"
        minSdk = 26
        targetSdk = 35
        versionCode = runNumber
        versionName = "1.0.$runNumber (облако $cloudVer)"
    }
    signingConfigs {
        create("mozgnet") {
            storeFile = file("mozgnet.keystore")
            storePassword = "android"
            keyAlias = "mozgnet"
            keyPassword = "android"
        }
    }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("mozgnet") }
        getByName("release") { isMinifyEnabled = false; signingConfig = signingConfigs.getByName("mozgnet") }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
