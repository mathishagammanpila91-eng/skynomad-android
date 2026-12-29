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
        mapOf("demobank" to "Acme Bank", "shop" to "Acme Shop", "login" to "Acme Login", "chat" to "Acme Chat", "mail" to "Acme Mail").forEach { (kind, title) ->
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
