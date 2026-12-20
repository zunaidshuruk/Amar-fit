package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.data.model.LegalContent
import com.example.presentation.settings.LegalDocumentScreen
import com.example.ui.theme.AppPalette
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.ThemeCache
import com.example.ui.theme.ThemePalettes

/** Opened from Health Connect's permission screen ("how is my data used"): shows the full privacy policy. */
class PrivacyPolicyActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val savedPalette = ThemeCache.load(this)?.let { ThemePalettes.byId(it) } ?: AppPalette.current
        setContent {
            MyApplicationTheme(darkTheme = true, palette = savedPalette) {
                LegalDocumentScreen(
                    title = "Privacy Policy",
                    content = LegalContent.PRIVACY_POLICY,
                    onNavigateBack = { finish() }
                )
            }
        }
    }
}
