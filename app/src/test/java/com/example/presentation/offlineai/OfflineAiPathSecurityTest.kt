package com.example.presentation.offlineai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class OfflineAiPathSecurityTest {

    @Test
    fun sanitizeModelFileNameRejectsTraversalAndWrongExtensions() {
        assertNull(OfflineAiViewModel.sanitizeModelFileName("../../etc/passwd.litertlm"))
        assertNull(OfflineAiViewModel.sanitizeModelFileName(".."))
        assertNull(OfflineAiViewModel.sanitizeModelFileName("model.bin"))
        assertNull(OfflineAiViewModel.sanitizeModelFileName("   "))
        assertEquals(
            "fallback.litertlm",
            OfflineAiViewModel.sanitizeModelFileName("../evil.litertlm", fallback = "fallback.litertlm")
        )
    }

    @Test
    fun sanitizeModelFileNameStripsDirectoriesAndNormalizesSafeNames() {
        assertEquals(
            "gemma-4-E2B-it.litertlm",
            OfflineAiViewModel.sanitizeModelFileName("folder/sub/gemma-4-E2B-it.litertlm")
        )
        assertEquals(
            "my_model.litertlm",
            OfflineAiViewModel.sanitizeModelFileName("my model.litertlm")
        )
    }

    @Test
    fun resolveSafeModelFileBlocksDirectoryEscape() {
        val tempDir = Files.createTempDirectory("models_test").toFile()
        try {
            val safe = OfflineAiViewModel.resolveSafeModelFile(tempDir, "model.litertlm")
            assertTrue(safe.canonicalPath.startsWith(tempDir.canonicalPath + File.separator))

            assertThrows(SecurityException::class.java) {
                OfflineAiViewModel.resolveSafeModelFile(tempDir, "../escape.litertlm")
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
