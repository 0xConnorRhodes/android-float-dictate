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
        setContent {
            KeyboardDictateTheme {
                SetupScreen()
            }
        }
    }
}
