plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.protobuf")
}

android {
    namespace = "me.onetincan.grunt"
    compileSdk = 35

    // Pinned rather than left to the AGP default.
    //
    // Two reasons. A pinned build-tools version is what makes a build
    // reproducible, because the tools are what emit the XML and PNG inside the
    // APK. And F-Droid builds in a fixed image with a fixed set of build-tools
    // available, so an unpinned version can resolve differently there than it
    // does here, which is the class of difference that shows up as a mysterious
    // build failure on their infrastructure and not on mine.
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "me.onetincan.grunt"
        // API 30 is the floor for reliable Keystore + biometric per-use auth.
        minSdk = 30
        targetSdk = 35
        // Literals, not computed. F-Droid's update checker scrapes these from
        // the build file with a regex; a value derived at build time is
        // invisible to it and silently disables auto-updates.
        versionCode = 1
        versionName = "0.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
    }

    // The transport contract is shared with the Rust side; it lives at the
    // repository root, two levels up from this module.
    //
    // `proto` is added to the Android source sets by the protobuf plugin at
    // runtime, so the Kotlin DSL has no typed accessor for it. `withGroovyBuilder`
    // is the documented escape hatch and is what the plugin's own Kotlin-DSL
    // test project uses.
    //
    // The path is `../../proto` (app -> gruntd -> repo root), resolved against
    // the module directory. Getting this wrong makes `generateProto` a no-op
    // rather than an error, so the generated stubs simply never appear.
    sourceSets.getByName("main").withGroovyBuilder {
        "proto" {
            "srcDir"(project.file("../../proto"))
        }
    }
}

// Generate protobuf messages and gRPC-Java/Kotlin stubs from ../../proto/grunt.proto.
//
// Uses the FULL protobuf runtime, not lite. `protoc-gen-grpc-java` emits a
// service base class that calls `getDescriptor()` and implements
// `BindableService`, neither of which exists in the lite runtime, so mixing
// `option("lite")` with the grpc plugin fails to compile. The cost is a little
// APK size; the alternative is not building at all.
protobuf {
    protoc {
        artifact = "com.google.protobuf:protoc:3.25.3"
    }
    plugins {
        create("grpc") {
            artifact = "io.grpc:protoc-gen-grpc-java:1.65.1"
        }
        create("grpckt") {
            artifact = "io.grpc:protoc-gen-grpc-kotlin:1.4.1:jdk8@jar"
        }
    }
    generateProtoTasks {
        all().forEach { task ->
            task.plugins {
                create("grpc")
                create("grpckt")
            }
            task.builtins {
                // Plain Java output: no "lite" option, matching the grpc plugin.
                create("java")
            }
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.4")
    implementation("androidx.activity:activity-compose:1.9.1")
    // EdgeToEdge, so the Chirpy canvas reaches the screen edges.
    implementation("androidx.activity:activity-ktx:1.9.1")

    // Compose, for the approval UI. The compiler plugin version comes from the
    // Kotlin plugin applied at the root, so no composeOptions block is needed.
    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    // The extended icon set: the core set has barely two dozen glyphs, which
    // forced generic choices like a bulleted list for "devices". R8 strips the
    // unused ones from a release build; the debug APK carries them all.
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // Biometric approval: this is the R2 gate, one prompt per assertion.
    // `FragmentActivity` comes from appcompat via the fragment dependency,
    // which BiometricPrompt requires.
    implementation("androidx.biometric:biometric:1.2.0-alpha05")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.fragment:fragment-ktx:1.8.2")

    // gRPC runtime + generated stubs.
    //
    // okhttp rather than netty: much smaller, and the phone holds one or two
    // connections. netty-shaded would pull in a TLS stack we do not need yet
    // (mTLS is a later step; see INTERFACES.md).
    //
    // The full protobuf runtime, not `-lite`: the generated gRPC service base
    // class needs `getDescriptor()` and `BindableService`, which lite omits.
    implementation("io.grpc:grpc-okhttp:1.65.1")
    implementation("io.grpc:grpc-stub:1.65.1")
    implementation("io.grpc:grpc-protobuf:1.65.1")
    implementation("io.grpc:grpc-kotlin-stub:1.4.1")
    implementation("com.google.protobuf:protobuf-java:3.25.3")
    implementation("com.google.protobuf:protobuf-kotlin:3.25.3")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Generated stubs reference javax.annotation.Generated.
    compileOnly("javax.annotation:javax.annotation-api:1.3.2")

    // Plain-JVM unit tests for the CBOR codec, CTAP2 core and credential
    // store. No device, no emulator: `./gradlew :app:testDebugUnitTest`.
    //
    // JUnit 4 rather than kotlin.test: kotlin.test ships assertion functions but
    // no test runner, so Gradle would discover nothing and report success with
    // zero tests run.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")

    // Instrumented tests need a device or emulator.
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.1")
}
