package com.vixion

import org.junit.Assert.assertEquals
import java.io.File

/** Golden files in the repo-level `contracts/` folder, which the Python modules' tests read too. */
object Contracts {
    private val directory = File(checkNotNull(System.getProperty("vixion.contracts")) { "vixion.contracts not set by Gradle" })

    /** True when run with -PregenerateContracts=true: golden files are rewritten from the Kotlin output. */
    val regenerate: Boolean = System.getProperty("vixion.regenerateContracts").toBoolean()

    fun file(relativePath: String) = File(directory, relativePath)

    fun read(relativePath: String): String = file(relativePath).readText(Charsets.UTF_8)

    /** Asserts that [actual] is byte-identical to the golden file, or rewrites the file in regenerate mode. */
    fun assertGolden(relativePath: String, actual: String) {
        val target = file(relativePath)
        if (regenerate) {
            target.parentFile?.mkdirs()
            target.writeText(actual, Charsets.UTF_8)
        } else {
            assertEquals("golden file $relativePath drifted", target.readText(Charsets.UTF_8), actual)
        }
    }
}
