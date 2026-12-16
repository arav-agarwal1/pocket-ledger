import org.gradle.testing.jacoco.tasks.JacocoReport

plugins {
    // AGP 9 provides Kotlin itself. Do not add org.jetbrains.kotlin.android — it is
    // incompatible with AGP 9's DSL and the build fails at configuration time.
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.android.junit5)
    jacoco
}

// The upload key stays outside the repository. These are the phase-0 CI contract names; the
// keystore variable is a path to a file injected by CI, never key bytes or a repository-relative
// path. Values are read only to configure the upload signing config when all four are present.
val uploadSigningVariables =
    linkedMapOf(
        "LEDGER_UPLOAD_KEYSTORE" to providers.environmentVariable("LEDGER_UPLOAD_KEYSTORE"),
        "LEDGER_UPLOAD_STORE_PASSWORD" to providers.environmentVariable("LEDGER_UPLOAD_STORE_PASSWORD"),
        "LEDGER_UPLOAD_KEY_ALIAS" to providers.environmentVariable("LEDGER_UPLOAD_KEY_ALIAS"),
        "LEDGER_UPLOAD_KEY_PASSWORD" to providers.environmentVariable("LEDGER_UPLOAD_KEY_PASSWORD"),
    )
val uploadSigningConfigured = uploadSigningVariables.values.all { !it.orNull.isNullOrBlank() }

android {
    namespace = "dev.pocketledger.app"

    // Current androidx requires compiling against 37. targetSdk stays at 35 —
    // compiling against a newer SDK is independent of opting in to its behaviour.
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.pocketledger.app"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        val integrityProjectNumber =
            providers
                .environmentVariable("LEDGER_PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER")
                .orElse("0")
                .get()
                .toLongOrNull() ?: 0L
        buildConfigField("long", "PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER", "${integrityProjectNumber}L")
        buildConfigField("boolean", "PLAY_INTEGRITY_ENABLED", "true")
    }

    // The app owns its locale switch and both English and Hindi must stay in the base APK.
    // Otherwise Play may split Hindi out and the offline one-tap switch becomes incomplete.
    bundle {
        language {
            enableSplit = false
        }
    }

    signingConfigs {
        create("upload") {
            if (uploadSigningConfigured) {
                storeFile = file(uploadSigningVariables.getValue("LEDGER_UPLOAD_KEYSTORE").get())
                storePassword = uploadSigningVariables.getValue("LEDGER_UPLOAD_STORE_PASSWORD").get()
                keyAlias = uploadSigningVariables.getValue("LEDGER_UPLOAD_KEY_ALIAS").get()
                keyPassword = uploadSigningVariables.getValue("LEDGER_UPLOAD_KEY_PASSWORD").get()
            }
        }
    }

    // SPEC.md §16. All three install side by side; base URLs are never hardcoded in Kotlin.
    buildTypes {
        getByName("debug") {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            isPseudoLocalesEnabled = true
            buildConfigField("String", "API_BASE_URL", "\"http://10.0.2.2:8000/v1\"")
            buildConfigField("String", "FIXED_OTP", "\"123456\"")
            // A real stub: no live Play request and no plausible fake verdict.
            buildConfigField("boolean", "PLAY_INTEGRITY_ENABLED", "false")
            enableUnitTestCoverage = true
            enableAndroidTestCoverage = true
        }

        create("staging") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".staging"
            versionNameSuffix = "-staging"
            isPseudoLocalesEnabled = false
            matchingFallbacks += listOf("debug")
            buildConfigField("String", "API_BASE_URL", "\"https://api.staging.example.com/v1\"")
            buildConfigField("String", "FIXED_OTP", "null")
            buildConfigField("boolean", "PLAY_INTEGRITY_ENABLED", "true")
        }

        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("upload")
            buildConfigField("String", "API_BASE_URL", "\"https://api.example.com/v1\"")
            buildConfigField("String", "FIXED_OTP", "null")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // minSdk 24 has no java.time. Every timestamp in the protocol is a UTC instant and
        // entry_date is a bare local date (SPEC.md §14), so java.time is load-bearing from
        // this phase onward — desugaring it beats a SimpleDateFormat that phase 3 deletes.
        isCoreLibraryDesugaringEnabled = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests {
            // The bootstrap decision tree calls android.util.Log, which otherwise throws
            // "not mocked" on the JVM. Nothing under test asserts on a framework return value —
            // the Android-only code (TokenStore, DeviceInfo) sits behind interfaces.
            isReturnDefaultValues = true
        }
    }

    lint {
        lintConfig = file("../lint.xml")
        warningsAsErrors = true
    }
}

ktlint {
    version.set(libs.versions.ktlint.get())
    ignoreFailures.set(false)
}

jacoco {
    toolVersion = "0.8.13"
}

tasks.register<JacocoReport>("jacocoDebugUnitTestReport") {
    group = "verification"
    description = "Collect line and branch coverage from the debug JVM unit suite."
    dependsOn("testDebugUnitTest")

    reports {
        xml.required.set(true)
        html.required.set(true)
        csv.required.set(false)
        xml.outputLocation.set(layout.buildDirectory.file("reports/jacoco/debugUnitTest/jacoco.xml"))
        html.outputLocation.set(layout.buildDirectory.dir("reports/jacoco/debugUnitTest/html"))
    }

    val generated =
        listOf(
            "**/R.class",
            "**/R$*.class",
            "**/BuildConfig.*",
            "**/Manifest*.*",
            "**/PocketLedgerApplication.*",
            "**/*_Factory.*",
            "**/*_Hilt*.*",
            "**/Hilt_*.*",
            "**/*_MembersInjector.*",
            "**/Dagger*.*",
        )
    classDirectories.setFrom(
        files(
            fileTree(layout.buildDirectory.dir("intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes")) {
                exclude(generated)
            },
            fileTree(layout.buildDirectory.dir("intermediates/javac/debug/compileDebugJavaWithJavac/classes")) {
                exclude(generated)
            },
        ),
    )
    sourceDirectories.setFrom(files("src/main/java"))
    executionData.setFrom(
        layout.buildDirectory.file(
            "outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec",
        ),
    )
}

tasks.register<JacocoReport>("jacocoDebugCombinedReport") {
    group = "verification"
    description =
        "Combine debug JVM and the latest connected-device execution data. " +
        "Run connectedDebugAndroidTest first."
    dependsOn("testDebugUnitTest")

    reports {
        xml.required.set(true)
        html.required.set(true)
        csv.required.set(false)
        xml.outputLocation.set(layout.buildDirectory.file("reports/jacoco/debugCombined/jacoco.xml"))
        html.outputLocation.set(layout.buildDirectory.dir("reports/jacoco/debugCombined/html"))
    }

    val generated =
        listOf(
            "**/R.class",
            "**/R$*.class",
            "**/BuildConfig.*",
            "**/Manifest*.*",
            "**/PocketLedgerApplication.*",
            "**/*_Factory.*",
            "**/*_Hilt*.*",
            "**/Hilt_*.*",
            "**/*_MembersInjector.*",
            "**/Dagger*.*",
        )
    classDirectories.setFrom(
        files(
            fileTree(layout.buildDirectory.dir("intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes")) {
                exclude(generated)
            },
            fileTree(layout.buildDirectory.dir("intermediates/javac/debug/compileDebugJavaWithJavac/classes")) {
                exclude(generated)
            },
        ),
    )
    sourceDirectories.setFrom(files("src/main/java"))
    executionData.setFrom(
        layout.buildDirectory.file(
            "outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec",
        ),
        fileTree(
            layout.buildDirectory.dir("outputs/code_coverage/debugAndroidTest/connected"),
        ) {
            include("**/*.ec")
        },
    )
}

// Room writes the schema of every version it compiles to app/schemas/ and the JSON is committed.
// It is the artefact that makes "version 1 is the complete schema, so phases 4, 8 and 9 write no
// migration" checkable rather than asserted: a change to any entity shows up as a diff in review.
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    implementation(libs.androidx.core.ktx)

    // One cold-start frame, held until §4.4 has decided which screen this is. Android 12+ draws a
    // system splash whether the app asks for one or not, so the choice is between holding that one
    // and handing off from it to a second, drawn one — and the handoff is what the eye reads as a
    // flicker. See `MainActivity` and `res/values/themes.xml`.
    implementation(libs.androidx.core.splashscreen)

    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)

    // Per-app language only — SPEC.md invariant 9 and the settings language row. MainActivity uses
    // AppCompatActivity so `AppCompatDelegate.setApplicationLocales` has an active delegate on
    // every supported API level; all merchant-visible UI remains Compose.
    implementation(libs.androidx.appcompat)

    // Terms, privacy and help open in a Custom Tab rather than handing the merchant to another
    // app. Not a WebView: the app declares none and owns
    // no browser settings, and the tab still shows the real address it loaded.
    implementation(libs.androidx.browser)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.ui.text.google.fonts)
    implementation(libs.compose.material3)

    implementation(libs.hilt.android)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.navigation.compose)
    ksp(libs.hilt.compiler)

    // local ledger — SPEC.md §17 data/local, §2 "Local SQLite (Room)"
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.room.paging)
    implementation(libs.androidx.paging.runtime)
    implementation(libs.androidx.paging.compose)
    ksp(libs.androidx.room.compiler)

    // sync retries — SPEC.md §6's backoff tail outlives the process, and "connectivity regained"
    // has to reach a device whose app has been killed. One-shot requests only; §6 rules out a timer.
    implementation(libs.androidx.work.runtime.ktx)

    // identity — SPEC.md §17 data/identity, decision I4
    implementation(libs.androidx.security.crypto)
    implementation(libs.play.services.blockstore)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.play.integrity)
    implementation(libs.play.install.referrer)
    implementation(libs.play.services.ads.identifier)

    // §12's flexible update flow. The hard gate uses a Play deep link; the dismissible
    // prompt stays in-app while Play downloads the update.
    implementation(libs.play.app.update)

    // remote — SPEC.md §17 data/remote
    implementation(libs.retrofit)
    implementation(libs.retrofit.serialization)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.kotlinx.serialization.json)

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly(libs.junit.platform.launcher)

    // Room's SQL, its type converters and the outbox transaction boundary are only real on a
    // device. They run under JUnit 4 because that is what androidx.test speaks; the JUnit 5
    // suite above stays the home of everything in domain/, which needs no Android at all.
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.androidx.paging.testing)
    androidTestImplementation(libs.kotlinx.coroutines.test)
}

// An empty signingConfig would otherwise allow some release tasks to get far enough to emit an
// unsigned artifact or fail with an opaque AGP message. Validate only a graph that actually packages
// or signs release: developers can build and test debug/staging without access to upload secrets.
val releaseSigningTaskNames = setOf("packageRelease", "signReleaseBundle")
gradle.taskGraph.whenReady {
    if (allTasks.any { it.project == project && it.name in releaseSigningTaskNames }) {
        val missing =
            uploadSigningVariables
                .filterValues { it.orNull.isNullOrBlank() }
                .keys
        if (missing.isNotEmpty()) {
            throw GradleException(
                "Release signing requires CI-injected upload-key variables. " +
                    "Missing: ${missing.joinToString()}. No release artifact was produced.",
            )
        }

        val keystore = file(uploadSigningVariables.getValue("LEDGER_UPLOAD_KEYSTORE").get())
        if (!keystore.isFile) {
            throw GradleException(
                "Release signing variable LEDGER_UPLOAD_KEYSTORE does not point to a readable file. " +
                    "No release artifact was produced.",
            )
        }
    }
}
