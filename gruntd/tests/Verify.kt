// Standalone runner for gruntd's plain-JVM tests.
//
// Run with ./verify-kotlin.sh. It reflectively invokes the @Test methods on the
// test classes in app/src/test/, so those files are the single source of truth
// and nothing is duplicated here. No JUnit jar is needed: this just looks for
// the annotation by name and calls the method.
//
// The point is to verify the Android-free logic (CBOR, CTAP2 dispatch,
// credential storage) without an Android SDK or Gradle.

import java.lang.reflect.InvocationTargetException

private var passed = 0
private var failed = 0
private val failures = mutableListOf<String>()

private fun runClass(className: String) {
    val clazz = try {
        Class.forName(className)
    } catch (e: ClassNotFoundException) {
        println("SKIP  $className (not on the classpath)")
        return
    }

    val instance = clazz.getDeclaredConstructor().newInstance()
    // Method order from reflection is unspecified; sort so output is stable.
    val methods = clazz.declaredMethods
        .filter { m -> m.annotations.any { it.annotationClass.simpleName == "Test" } }
        .sortedBy { it.name }

    if (methods.isEmpty()) {
        println("SKIP  $className (no @Test methods)")
        return
    }

    for (m in methods) {
        m.isAccessible = true
        val label = "${clazz.simpleName}.${m.name}"
        try {
            // Kotlin test methods with backtick names have no parameters.
            if (m.parameterCount == 0) {
                m.invoke(instance)
            } else {
                continue
            }
            passed++
            println("PASS  $label")
        } catch (e: InvocationTargetException) {
            failed++
            val cause = e.targetException
            failures += label
            println("FAIL  $label")
            println("        ${cause::class.simpleName}: ${cause.message}")
        } catch (e: Throwable) {
            failed++
            failures += label
            println("FAIL  $label")
            println("        ${e::class.simpleName}: ${e.message}")
        }
    }
}

fun main() {
    // Test classes that have no Android dependencies.
    runClass("me.onetincan.grunt.CborTest")
    runClass("me.onetincan.grunt.CoseKeyTest")
    runClass("me.onetincan.grunt.Ctap2CoreTest")
    runClass("me.onetincan.grunt.EncryptedStoreTest")
    runClass("me.onetincan.grunt.Ctap2MessagesTest")

    println()
    if (failed == 0) {
        println("ALL $passed PASSED")
    } else {
        println("$failed FAILED, $passed passed")
        failures.forEach { println("  - $it") }
        kotlin.system.exitProcess(1)
    }
}
