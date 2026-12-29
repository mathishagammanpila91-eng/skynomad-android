plugins {
    id("com.android.application") version "8.7.3"
}

android {
    namespace = "com.skynomad.testapp"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.skynomad.test"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1"
    }
    flavorDimensions += "kind"
    productFlavors {
        mapOf("demobank" to "Demo Bank", "shop" to "Demo Shop", "login" to "Demo Login", "chat" to "Demo Chat", "mail" to "Demo Mail").forEach { (kind, title) ->
            create(kind) {
                dimension = "kind"
                applicationIdSuffix = ".$kind"
                manifestPlaceholders["title"] = title
                buildConfigField("String", "KIND", "\"$kind\"")
            }
        }
    }
    buildFeatures { buildConfig = true }
}
