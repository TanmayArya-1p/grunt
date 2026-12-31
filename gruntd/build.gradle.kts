// Root build file. Plugin versions live here with `apply false`; the phone app
// is the `:app` subproject.
//
// Versions were chosen to work together, which matters more than each being
// newest. Two constraints drove the picks:
//
//   * AGP 8.5.x requires JDK 17 or 21. **JDK 25 will not work.** Install a
//     JDK 17/21 and point Gradle at it (see gradle.properties).
//   * The Compose compiler is a Kotlin plugin from Kotlin 2.0 onward. With
//     Kotlin 2.x you apply `org.jetbrains.kotlin.plugin.compose`; with 1.9.x
//     you would instead set `composeOptions.kotlinCompilerExtensionVersion`.
//     We use Kotlin 2.0.21 so the plugin form applies.
plugins {
    id("com.android.application") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false

    // Protobuf + gRPC Kotlin codegen for the transport contract in ../proto.
    id("com.google.protobuf") version "0.9.4" apply false
}
