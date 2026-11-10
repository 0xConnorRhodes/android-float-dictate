package com.connor.keyboarddictate.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.widget.EditText
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.connor.keyboarddictate.SettingsStore

@Composable
fun SetupScreen() {
    val context = LocalContext.current
    val store = remember { SettingsStore(context) }
    val initial = remember { store.get() }
    var apiKey by remember { mutableStateOf(initial.apiKey) }
    var model by remember { mutableStateOf(initial.model) }
    var endpoint by remember { mutableStateOf(initial.endpoint) }
    var revealKey by remember { mutableStateOf(false) }
    var field by remember { mutableStateOf<EditText?>(null) }
    var resumeTick by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    val a11yOn = remember(resumeTick) {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ).orEmpty()
        enabled.contains(context.packageName)
    }
    val micGranted = remember(resumeTick) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun persist(key: String = apiKey, nextModel: String = model, nextEndpoint: String = endpoint) {
        store.save(SettingsStore.Settings(key, nextModel, nextEndpoint))
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Keyboard Dictate", style = MaterialTheme.typography.headlineMedium)
        Text(if (a11yOn) "Accessibility service is on" else "Accessibility service is off")
        Text(if (micGranted) "Microphone allowed" else "Microphone not allowed")
        Text("Try it", style = MaterialTheme.typography.titleMedium)
        AndroidView(
            modifier = Modifier
                .fillMaxWidth()
                .height(96.dp),
            factory = { ctx ->
                EditText(ctx).apply {
                    hint = "Text field"
                    textSize = 18f
                    setPadding(24, 24, 24, 24)
                    field = this
                }
            },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = {
                val edit = field ?: return@Button
                val activity = context as? Activity ?: return@Button
                edit.requestFocus()
                edit.post {
                    WindowCompat.getInsetsController(activity.window, edit)
                        .show(WindowInsetsCompat.Type.ime())
                }
            }) { Text("Show keyboard") }
            OutlinedButton(onClick = {
                val edit = field ?: return@OutlinedButton
                val activity = context as? Activity ?: return@OutlinedButton
                WindowCompat.getInsetsController(activity.window, edit)
                    .hide(WindowInsetsCompat.Type.ime())
                edit.clearFocus()
            }) { Text("Hide keyboard") }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
        Text(
            "A mic button appears above the keyboard. Tap it, speak, and tap again. " +
                "The words go into the field you were typing in. The button leaves when the keyboard does.",
        )
        Button(onClick = {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }) { Text("Open accessibility settings") }
        OutlinedButton(onClick = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }) {
            Text("Allow microphone")
        }
        OutlinedButton(onClick = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
            Text("Allow notifications")
        }
        Text(
            "If the service is missing from the accessibility list, open App info, " +
                "the menu, and Allow restricted settings, then come back.",
            style = MaterialTheme.typography.bodySmall,
        )

        OutlinedTextField(
            value = apiKey,
            onValueChange = {
                apiKey = it
                persist(key = it)
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Groq API key") },
            singleLine = true,
            visualTransformation = if (revealKey) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = {
                TextButton(onClick = { revealKey = !revealKey }) {
                    Text(if (revealKey) "Hide" else "Show")
                }
            },
        )
        OutlinedTextField(
            value = model,
            onValueChange = {
                model = it
                persist(nextModel = it)
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Model") },
            singleLine = true,
        )
        OutlinedTextField(
            value = endpoint,
            onValueChange = {
                endpoint = it
                persist(nextEndpoint = it)
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Endpoint") },
            singleLine = true,
        )
        Text(
            "Saved on this phone. Updating the app keeps them. Uninstalling removes them.",
            style = MaterialTheme.typography.bodySmall,
        )

        }
    }
}
