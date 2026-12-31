plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// CI sets these so the Updater can tell which commit and channel a test build came from.
val buildSha = providers.environmentVariable("PHOTOSORT_BUILD_SHA").orElse("").get()
    .lowercase().filter { it in '0'..'9' || it in 'a'..'f' }
val buildSource = providers.environmentVariable("PHOTOSORT_BUILD_SOURCE").orElse("local").get()
    .filter { it.isLetterOrDigit() || it == '-' }

android {
    namespace = "uk.daviduk.photosort"
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        applicationId = "uk.daviduk.photosort"
        minSdk = 33
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            // The phone needs arm64 only. The emulator tests pass -Pphotosort.abis=x86_64.
            abiFilters += providers.gradleProperty("photosort.abis").orElse("arm64-v8a").get().split(",")
        }
    }

    buildTypes {
        // For emulator tests and local work.
        debug {
            manifestPlaceholders["buildCommit"] = "sha-$buildSha"
            manifestPlaceholders["buildSource"] = buildSource
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            manifestPlaceholders["buildCommit"] = "sha-"
            manifestPlaceholders["buildSource"] = "release"
        }
        // Test builds for a real phone: the same as a release, but signed with the test key.
        // Not debuggable, because Play Protect blocked debuggable test builds of SwOp.
        create("beta") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            // Says which build it is wherever Android shows a version, such as 0.1.0-pr-8.24d616f.
            versionNameSuffix = "-$buildSource" + if (buildSha.isEmpty()) "" else ".${buildSha.take(7)}"
            matchingFallbacks += "release"
            manifestPlaceholders["buildCommit"] = "sha-$buildSha"
            manifestPlaceholders["buildSource"] = buildSource
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    androidResources {
        // Already compressed (gzip). Not named .gz, because the build would unpack and rename it.
        noCompress += "bin"
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.exifinterface)
    implementation(libs.litert)
    implementation(libs.litert.gpu)
    implementation(libs.opencv)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.uiautomator)
}

// The privacy rules, checked on the final merged manifest and the full library list.
androidComponents {
    onVariants { variant ->
        val name = variant.name.replaceFirstChar { it.uppercase() }
        val manifestCheck = tasks.register<CheckManifestTask>("check${name}Permissions") {
            manifest.set(variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.MERGED_MANIFEST))
            banned.set(
                listOf(
                    "android.permission.INTERNET",
                    "android.permission.ACCESS_NETWORK_STATE",
                    "android.permission.ACCESS_WIFI_STATE",
                    "android.permission.CHANGE_NETWORK_STATE",
                ),
            )
            report.set(layout.buildDirectory.file("reports/privacy/${variant.name}-permissions.txt"))
        }
        val libraryCheck = tasks.register<CheckLibrariesTask>("check${name}Libraries") {
            libraries.set(
                variant.runtimeConfiguration.incoming.resolutionResult.rootComponent.map { root ->
                    val seen = LinkedHashSet<String>()
                    fun visit(c: org.gradle.api.artifacts.result.ResolvedComponentResult) {
                        if (!seen.add(c.id.displayName)) return
                        c.dependencies.filterIsInstance<org.gradle.api.artifacts.result.ResolvedDependencyResult>()
                            .forEach { visit(it.selected) }
                    }
                    visit(root)
                    seen.toList()
                },
            )
            banned.set(
                listOf(
                    "com.google.mlkit",
                    "com.google.android.gms",
                    "com.google.firebase",
                    "com.google.mediapipe",
                    "com.microsoft.onnxruntime",
                    "com.squareup.okhttp",
                    "io.ktor",
                    "com.google.android.datatransport",
                ),
            )
            report.set(layout.buildDirectory.file("reports/privacy/${variant.name}-libraries.txt"))
        }
        // Every way of building an APK runs the checks first.
        tasks.configureEach {
            if (this.name == "package$name" || this.name == "assemble$name") dependsOn(manifestCheck, libraryCheck)
        }
    }
}
