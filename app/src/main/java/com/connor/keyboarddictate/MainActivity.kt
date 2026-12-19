package com.connor.keyboarddictate

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.connor.keyboarddictate.ui.KeyboardDictateTheme
import com.connor.keyboarddictate.ui.SetupScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // A settings bundle opened from the synced settings folder (a
        // VIEW intent for a JSON file): hand it to the setup screen,
        // whose import section offers the one approval tap.
        val pendingImport = intent?.takeIf {
            it.action == android.content.Intent.ACTION_VIEW && it.type == "application/json"
        }?.data?.toString()
        setContent {
            KeyboardDictateTheme {
                SetupScreen(pendingImportUri = pendingImport)
            }
        }
    }
}
