package me.onetincan.grunt

/**
 * Test support for gruntd's plain-JVM tests.
 *
 * The tests are annotated with **JUnit 4's `org.junit.Test`**, which is what
 * Gradle's `testDebugUnitTest` discovers. An earlier version of this file
 * declared its own `@Test`, which nothing discovered: `./gradlew test` passed
 * with zero tests run, which is worse than failing.
 *
 * The standalone runner in `tests/Verify.kt` looks for the same annotation by
 * simple name, so one set of test files works under both Gradle and bare
 * `kotlinc`.
 *
 * Assertions live here rather than using `kotlin.test.*`, because `kotlin.test`
 * does not ship a JUnit runner: on its own it only provides the assertion
 * functions, and Gradle needs a real framework to discover and run them.
 */
object Assertions

/** Asserts two values are equal. */
fun <T> assertEquals(expected: T, actual: T, message: String? = null) {
    if (expected != actual) {
        throw AssertionError(message ?: "expected <$expected> but was <$actual>")
    }
}

/** Asserts two byte arrays are equal in content. */
fun assertContentEquals(expected: ByteArray, actual: ByteArray, message: String? = null) {
    if (!expected.contentEquals(actual)) {
        throw AssertionError(
            message ?: "expected <${expected.joinToString("") { "%02x".format(it) }}> " +
                "but was <${actual.joinToString("") { "%02x".format(it) }}>",
        )
    }
}

/** Asserts a value is true. */
fun assertTrue(actual: Boolean, message: String? = null) {
    if (!actual) throw AssertionError(message ?: "expected true")
}

/** Asserts a value is false. */
fun assertFalse(actual: Boolean, message: String? = null) {
    if (actual) throw AssertionError(message ?: "expected false")
}

/** Asserts a value is null. */
fun assertNull(actual: Any?, message: String? = null) {
    if (actual != null) throw AssertionError(message ?: "expected null but was <$actual>")
}

/** Asserts a block throws the expected exception type, and returns it. */
inline fun <reified T : Throwable> assertFailsWith(message: String? = null, block: () -> Unit): T {
    try {
        block()
    } catch (e: Throwable) {
        if (e is T) return e
        throw AssertionError(
            message ?: "expected ${T::class.simpleName} but threw ${e::class.simpleName}: ${e.message}",
        )
    }
    throw AssertionError(message ?: "expected ${T::class.simpleName} but nothing was thrown")
}
