// gruntd — phone-side WebAuthn authenticator.
// Placeholder version catalogue, resolved from the settings repositories below.
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "gruntd"
include(":app")
