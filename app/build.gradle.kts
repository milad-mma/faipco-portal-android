plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val requireLocationOnEntry: Boolean =
    ((project.findProperty("requireLocationOnEntry") as String?) ?: "false").toBooleanStrict()
fun entryRequirement(name: String, fallback: Boolean): Boolean =
    (project.findProperty(name) as String?)?.toBooleanStrict() ?: fallback
// نسخه انتشار مستقل از شمارنده اجرای GitHub Actions است.
val releaseCode: Int = (System.getenv("FAIPCO_VERSION_CODE") ?: "10013").toInt()
val releaseName: String = (System.getenv("FAIPCO_VERSION_NAME") ?: "1.0.10")

android {
    namespace = "ir.faipco.portal"
    compileSdk = 34

    defaultConfig {
        applicationId = "ir.faipco.portal"
        minSdk = 23
        targetSdk = 34
        versionCode = releaseCode
        versionName = releaseName
        buildConfigField("boolean", "REQUIRE_LOCATION_ON_ENTRY", requireLocationOnEntry.toString())
        buildConfigField("boolean", "REQUIRE_FINE_LOCATION_ON_ENTRY", entryRequirement("requireFineLocationOnEntry", requireLocationOnEntry).toString())
        buildConfigField("boolean", "REQUIRE_BACKGROUND_LOCATION_ON_ENTRY", entryRequirement("requireBackgroundLocationOnEntry", requireLocationOnEntry).toString())
        buildConfigField("boolean", "REQUIRE_LOCATION_SERVICES_ON_ENTRY", entryRequirement("requireLocationServicesOnEntry", requireLocationOnEntry).toString())
        buildConfigField("boolean", "REQUIRE_NOTIFICATIONS_ON_ENTRY", entryRequirement("requireNotificationsOnEntry", true).toString())
        buildConfigField("boolean", "REQUIRE_BATTERY_UNRESTRICTED_ON_ENTRY", entryRequirement("requireBatteryUnrestrictedOnEntry", false).toString())
        buildConfigField("boolean", "REQUIRE_AUTOSTART_ON_ENTRY", entryRequirement("requireAutostartOnEntry", false).toString())
    }

    flavorDimensions += "environment"
    productFlavors {
        create("production") {
            dimension = "environment"
            val host = "portal.faipco.ir"
            manifestPlaceholders["portalHost"] = host
            manifestPlaceholders["setupScheme"] = "faipco"
            buildConfigField("String", "PORTAL_URL", "\"https://$host\"")
            resValue("string", "launchUrl", "https://$host/")
            resValue(
                "string",
                "asset_statements",
                "[{\\\"relation\\\": [\\\"delegate_permission/common.handle_all_urls\\\"], " +
                    "\\\"target\\\": {\\\"namespace\\\": \\\"web\\\", \\\"site\\\": \\\"https://$host\\\"}}]",
            )
        }
        create("staging") {
            dimension = "environment"
            applicationIdSuffix = ".test"
            val host = "portal-test.faipco.ir"
            manifestPlaceholders["portalHost"] = host
            // Keep the test app from hijacking faipco:// links of the production app.
            manifestPlaceholders["setupScheme"] = "faipco-test"
            buildConfigField("String", "PORTAL_URL", "\"https://$host\"")
            resValue("string", "launchUrl", "https://$host/")
            resValue(
                "string",
                "asset_statements",
                "[{\\\"relation\\\": [\\\"delegate_permission/common.handle_all_urls\\\"], " +
                    "\\\"target\\\": {\\\"namespace\\\": \\\"web\\\", \\\"site\\\": \\\"https://$host\\\"}}]",
            )
        }
    }

    signingConfigs {
        create("release") {
            val ksPath = System.getenv("KEYSTORE_FILE")
            if (ksPath != null) {
                storeFile = file(ksPath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        // Robolectric runtime Android SDK JARs are fetched separately from Gradle dependencies.
        // repo1.maven.org returned HTTP 429 on GitHub Actions for Android 15 instrumented SDK.
        // Use Google's read-only Maven Central mirror, which Robolectric itself uses on CI.
        unitTests.all {
            it.systemProperty(
                "robolectric.dependency.repo.url",
                (project.findProperty("robolectricRuntimeRepositoryUrl") as String?)
                    ?: "https://maven-central.storage-download.googleapis.com/maven2/",
            )
            it.systemProperty("robolectric.dependency.repo.id", "mavenCentralMirror")
        }
    }

    lint {
        // هشدارهای lint ساخت را متوقف نکنند (دسترسی‌ها در کد قبل از استفاده بررسی می‌شوند)
        abortOnError = false
        checkReleaseBuilds = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("com.google.androidbrowserhelper:androidbrowserhelper:2.5.0")
    implementation("com.google.android.gms:play-services-location:21.3.0")
    implementation("com.google.android.gms:play-services-base:18.5.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
