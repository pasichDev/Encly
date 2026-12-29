import dev.zacsweers.metro.gradle.OptionalBindingBehavior
import java.util.Properties

// Minimum line coverage (%) of the whole app (generated code excluded) enforced by koverVerify.
val koverMinLineCoverage = 85

// Derive the app version from the tracked root `version.properties` so versionName and
// versionCode always stay in sync and only one file needs bumping per release.
val versionProps = Properties().apply {
    rootProject.file("version.properties").inputStream().use { load(it) }
}
val appVersionMajor = versionProps.getProperty("VERSION_MAJOR").trim().toInt()
val appVersionMinor = versionProps.getProperty("VERSION_MINOR").trim().toInt()
val appVersionPatch = versionProps.getProperty("VERSION_PATCH").trim().toInt()
val appVersionName = "$appVersionMajor.$appVersionMinor.$appVersionPatch"
val appVersionCode = appVersionMajor * 10000 + appVersionMinor * 100 + appVersionPatch

// Release signing. Environment variables (CI secrets, see .github/workflows/release.yml) take
// precedence over an untracked keystore.properties. With neither, release stays unsigned.
val keystoreProps: Properties? = rootProject.file("keystore.properties")
    .takeIf { it.exists() }
    ?.let { file -> Properties().apply { file.inputStream().use { load(it) } } }

fun signingValue(envName: String, propName: String): String? =
    providers.environmentVariable(envName).orNull?.takeIf { it.isNotBlank() }
        ?: keystoreProps?.getProperty(propName)?.takeIf { it.isNotBlank() }

val releaseStoreFile = signingValue("ENCLY_KEYSTORE_PATH", "storeFile")
val releaseStorePassword = signingValue("ENCLY_KEYSTORE_PASSWORD", "storePassword")
val releaseKeyAlias = signingValue("ENCLY_KEY_ALIAS", "keyAlias")
val releaseKeyPassword = signingValue("ENCLY_KEY_PASSWORD", "keyPassword")
val hasReleaseSigning = listOf(
    releaseStoreFile,
    releaseStorePassword,
    releaseKeyAlias,
    releaseKeyPassword,
).all { it != null }

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.metro)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    // detekt (with the Compose rules) and Kover, from build-logic.
    id("encly.quality")
}

// Static analysis (default rules + Jetpack Compose rules, config/detekt/detekt.yml; the rest of the
// setup is in encly.quality). Legacy
// findings are captured in detekt-baseline.xml so only NEW issues fail. Fix new findings instead
// of regenerating the baseline; it should only ever shrink.
detekt {
    baseline = file("$projectDir/detekt-baseline.xml")
}

android {
    // Compose 1.13 needs Android 37.1 to compile against. This changes no runtime behaviour (targetSdk does).
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }
    namespace = "com.pasich.encly"

    defaultConfig {
        applicationId = "com.pasich.encly"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
            // The native libraries come stripped from their AARs. Stripping again would depend on whether the build
            // machine has an NDK, and the APK must be byte for byte the same on F-Droid's server as on CI.
            keepDebugSymbols += "**/*.so"
        }
        resources {
            excludes += listOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/license.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/notice.txt",
                "META-INF/ASL2.0",
                "META-INF/INDEX.LIST",
            )
        }
    }

    signingConfigs {
        create("release") {
            if (hasReleaseSigning) {
                storeFile = rootProject.file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    // Two distribution channels built from the same source and the same applicationId, so an
    // existing install keeps its data whichever channel upgrades it. `fdroid` carries no
    // store-specific UI (no "Rate app" link to Google Play); `play` carries no donation link,
    // which Google Play's Payments policy does not allow outside Play Billing.
    flavorDimensions += "distribution"
    productFlavors {
        create("fdroid") {
            dimension = "distribution"
            buildConfigField("boolean", "STORE_RATING_ENABLED", "false")
            buildConfigField("boolean", "DONATIONS_ENABLED", "true")
        }
        create("play") {
            dimension = "distribution"
            buildConfigField("boolean", "STORE_RATING_ENABLED", "true")
            buildConfigField("boolean", "DONATIONS_ENABLED", "false")
        }
    }

    // Keep only the app's own 10 languages in the APK and bundle, so the store listing does not
    // advertise the ~85 languages AndroidX libraries ship strings for. Keep in sync with the
    // values-* folders of :core:resources (src/commonMain/strings), res/xml/locales_config.xml and AppLanguage
    // (TranslationCompletenessTest).
    androidResources {
        localeFilters += listOf("en", "uk", "de", "fr", "es", "it", "pl", "pt", "nl", "ar")
    }

    // Google Play serves the `play` bundle (bundlePlayRelease). Language splits stay off: Play
    // would otherwise install only the device language's resources, and the in-app language
    // picker (Settings -> Language) could not switch to any other of the bundled languages.
    bundle {
        language {
            enableSplit = false
        }
    }

    // Do not embed the Google-encrypted dependency metadata blob in the APK signing block or
    // the bundle: F-Droid rejects it and it defeats reproducible builds.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            // Keep the commit hash (META-INF/version-control-info.textproto) out of release APKs and
            // bundles: the output then depends only on the sources, which reproducible builds
            // (F-Droid rebuilds the fdroid flavor and compares it) need.
            vcsInfo.include = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            isDebuggable = true
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    lint {
        // Actually gate CI on lint: fail the build on errors. Pre-existing issues are
        // captured in lint-baseline.xml so only newly introduced ones break the build
        // (mirrors the detekt new-code baseline approach).
        abortOnError = true
        warningsAsErrors = false
        baseline = file("lint-baseline.xml")
        // Severities (i18n, unused resources, security checks as errors) live in lint.xml.
        lintConfig = file("lint.xml")
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
        }
    }
}

// Dependency injection (compiler plugin): the graph is validated at compile time.
metro {
    // A Kotlin default on an injected constructor parameter stays a plain default: the parameter
    // is always taken from the graph, and a missing binding is an error instead of silently
    // falling back to the default (e.g. a lock event source that never locks).
    optionalBindingBehavior.set(OptionalBindingBehavior.DISABLED)
}

composeCompiler {
    reportsDestination = layout.buildDirectory.dir("compose_compiler")
}

// Baseline (ART) profiles are generated non-deterministically; F-Droid rebuilds the fdroid
// flavor and compares it byte-for-byte, so the fdroid variants ship without one.
tasks.configureEach {
    if (name.contains("Fdroid") && name.contains("ArtProfile")) {
        enabled = false
    }
}

// StoreMetadataTest, TranslationCompletenessTest and CodeQualityToolingTest read files outside the
// module; declare them as inputs so an edited store text, translation, changelog, workflow or tool
// config re-runs the unit tests instead of leaving them UP-TO-DATE.
tasks.withType<Test>().configureEach {
    inputs.dir(rootProject.file("fastlane/metadata/android"))
        .withPropertyName("storeMetadata")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(rootProject.file("core/resources/src/commonMain/strings"))
        .withPropertyName("translations")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(
        rootProject.file("CHANGELOG.md"),
        rootProject.file("version.properties"),
        rootProject.file(".github/workflows/publish-play.yml"),
    ).withPropertyName("releaseFiles").withPathSensitivity(PathSensitivity.RELATIVE)
    // CodeQualityToolingTest reads the lint/detekt/CI configuration and runs the git hooks.
    inputs.dir(rootProject.file(".githooks"))
        .withPropertyName("gitHooks")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(
        rootProject.file(".github/workflows/android.yml"),
        rootProject.file("config/detekt/detekt.yml"),
        rootProject.file("build-logic/src/main/kotlin/encly.quality.gradle.kts"),
        file("lint.xml"),
    ).withPropertyName("qualityConfig").withPathSensitivity(PathSensitivity.RELATIVE)
}

// Coverage: `./gradlew :app:koverXmlReportFdroidDebug :app:koverVerifyFdroidDebug`.
// The gate covers what the app itself holds: the activities, the graph and the Android adapters of the
// platform interfaces. The domain, the data logic and the UI are :shared (its own 85 % gate).
kover {
    reports {
        variant("fdroidDebug") {
            filters {
                // Code the compilers and annotation processors write, not this project.
                excludes {
                    classes(
                        "*.BuildConfig",
                        "*.R",
                        "*.R$*",
                        "*ComposableSingletons*",
                        "*MetroFactory*",
                        "*MetroContributionTo*",
                        "*MetroMembersInjector*",
                        "*AppGraph\$Impl*",
                        "*_Impl",
                        "*_Impl$*",
                        "*\$DefaultImpls",
                        // The system BiometricPrompt and its callbacks need a device (androidx.biometric shows
                        // a dialog Robolectric cannot answer); what wraps and unwraps the key around them is
                        // tested in BiometricManagerTest.
                        "*KeystoreBiometricManager*",
                    )
                    // The graph's binding containers only declare which implementation answers an interface.
                    annotatedBy("dev.zacsweers.metro.BindingContainer")
                }
            }
            verify {
                rule("App line coverage") {
                    minBound(koverMinLineCoverage)
                }
            }
        }
    }
}

dependencies {
    // The shared layers (Kotlin Multiplatform libraries): texts and flags, crypto, the security core.
    implementation(project(":core:common"))
    implementation(project(":core:crypto"))
    implementation(project(":core:security"))

    // The domain, the repositories, the backup / import / export logic and the whole UI (Compose Multiplatform);
    // the app implements the platform interfaces they declare (documents, links, window, clipboard...).
    implementation(project(":shared"))

    // The block editor (Kotlin Multiplatform library); the app binds its extension points.
    implementation(project(":editor"))
    // The encrypted vault database (Room + Sealite): entities, DAOs, migrations, SecureDatabaseManager.
    implementation(project(":core:database"))
    // Every string and plural the UI shows (Compose Multiplatform resources, generated Res class).
    implementation(project(":core:resources"))

    // Jetpack Compose: every androidx.compose module takes its version from the BOM.
    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    debugImplementation(composeBom)
    testImplementation(composeBom)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    // ProcessLifecycleOwner for app foreground/background detection (auto re-lock).
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.activity.compose)
    // Per-app language (AppCompatDelegate.setApplicationLocales) on every supported API level.
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.foundation)
    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(libs.androidx.core.splashscreen)

    // Room (the schema and the compiler are in :core:database)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.core.ktx)

    // Coroutines
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)

    // Biometric Authentication
    implementation(libs.androidx.biometric)

    // Metro: compile-time dependency injection (compiler plugin) and its ViewModel integration
    implementation(libs.metrox.viewmodel)
    implementation(libs.metrox.viewmodel.compose)

    // Other dependencies
    implementation(libs.androidx.datastore.preferences)

    // Serialization
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.serialization.json.io)

    // Bytes and streams (Source / Sink), so import, export and hand-off do not depend on java.io
    implementation(libs.kotlinx.io.core)

    // Date and time
    implementation(libs.kotlinx.datetime)

    // detekt rule set for Jetpack Compose (Apache-2.0); runs only inside the detekt task.
    detektPlugins(libs.compose.rules.detekt)

    // Тести
    testImplementation(libs.junit)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.mockito.core)
    testImplementation(libs.kotlinx.coroutines.test)
    // Compose UI tests run on the JVM under Robolectric (src/test/**/ui), no emulator needed.
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
