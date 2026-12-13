package com.example.util

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Numbers shown to the user or sent to the AI must not depend on the phone's language.
 * With a comma-decimal locale "%.1f" prints "72,5" and a Bangla locale prints Bangla digits in "%02d:%02d",
 * so every format call that uses a % pattern must pass Locale.US.
 */
class NumberFormatGuardTest {

    private fun appDir(): File = listOf(File("."), File("app")).first { File(it, "src/main/AndroidManifest.xml").exists() }

    @Test
    fun everyPercentFormatCallPassesALocale() {
        val literalFormat = Regex(""""(?:[^"\\\n$]|\\.)*%[0-9.,]*[dfs](?:[^"\\\n$]|\\.)*"\s*\.format\((?!\s*(?:java\.util\.)?Locale)""")
        val stringFormat = Regex("""String\.format\(\s*(?!(?:java\.util\.)?Locale)""")
        val offenders = File(appDir(), "src/main/java").walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line ->
                val t = line.trim()
                if (t.startsWith("//") || t.startsWith("*")) null
                else if (literalFormat.containsMatchIn(line) || stringFormat.containsMatchIn(line)) "${f.name}:${i + 1}" else null
            }
        }.toList()
        assertTrue("These format calls need Locale.US: $offenders", offenders.isEmpty())
    }
}
