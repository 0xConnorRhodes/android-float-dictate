package com.connor.keyboarddictate.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.view.WindowManager
import android.widget.EditText
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.layout.heightIn
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.connor.keyboarddictate.R
import com.connor.keyboarddictate.SettingsStore
import com.connor.keyboarddictate.ReplacementRule
import com.connor.keyboarddictate.Template
import com.connor.keyboarddictate.ConnectionTest
import com.connor.keyboarddictate.SyncHealth
import com.connor.keyboarddictate.Templates
import com.connor.keyboarddictate.WordReplacements
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SetupScreen(pendingImportUri: String? = null) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val store = remember { SettingsStore(context) }
    val initial = remember { store.get() }
    var apiKey by remember { mutableStateOf(initial.apiKey) }
    var model by remember { mutableStateOf(initial.model) }
    var endpoint by remember { mutableStateOf(initial.endpoint) }
    var buttonSizeDp by remember { mutableIntStateOf(store.buttonSizeDp()) }
    var buttonBg by remember { mutableIntStateOf(store.buttonBgColor()) }
    var buttonFg by remember { mutableIntStateOf(store.buttonFgColor()) }
    var buttonOpacity by remember { mutableIntStateOf(store.buttonOpacityPercent()) }
    var revealKey by remember { mutableStateOf(false) }
    var field by remember { mutableStateOf<EditText?>(null) }
    var resumeTick by remember { mutableIntStateOf(0) }
    val pagerState = rememberPagerState(pageCount = { 4 })
    val pagerScope = rememberCoroutineScope()
    var proofreadModel by remember { mutableStateOf(store.proofreadModel()) }
    var proofreadEndpoint by remember { mutableStateOf(store.proofreadEndpoint()) }
    val initialCouch = remember { store.get() }
    var couchUrl by remember { mutableStateOf(initialCouch.couchUrl) }
    var couchUser by remember { mutableStateOf(initialCouch.couchUser) }
    var couchPassword by remember { mutableStateOf(initialCouch.couchPassword) }
    var couchDb by remember { mutableStateOf(initialCouch.couchDb) }
    var revealCouchPassword by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Template?>(null) }
    var creating by remember { mutableStateOf(false) }
    var editingReplacement by remember { mutableStateOf<ReplacementRule?>(null) }
    var creatingReplacement by remember { mutableStateOf(false) }
    var pickerFor by remember { mutableStateOf<String?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val ink = MaterialTheme.colorScheme.onBackground
    val onSurface = MaterialTheme.colorScheme.onSurface
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = onSurface,
        unfocusedTextColor = onSurface,
        disabledTextColor = onSurface.copy(alpha = 0.6f),
        focusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
        unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
        cursorColor = MaterialTheme.colorScheme.primary,
        focusedBorderColor = MaterialTheme.colorScheme.primary,
        unfocusedBorderColor = MaterialTheme.colorScheme.outline,
    )

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Template cache reads are instant; sync pushes/pulls in the background.
    LaunchedEffect(resumeTick) {
        SyncHealth.load(context)
        Templates.refresh(context)
        Templates.sync(context)
        WordReplacements.refresh(context)
        WordReplacements.sync(context)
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
        store.save(
            SettingsStore.Settings(
                apiKey = key,
                model = nextModel,
                endpoint = nextEndpoint,
                couchUrl = couchUrl,
                couchUser = couchUser,
                couchPassword = couchPassword,
                couchDb = couchDb,
            )
        )
    }

    fun persistSize(next: Int) {
        val snapped = SettingsStore.snapButtonDp(next)
        if (snapped == buttonSizeDp && snapped == store.buttonSizeDp()) return
        buttonSizeDp = snapped
        val wm = context.getSystemService(WindowManager::class.java)
        val metrics = wm.currentWindowMetrics
        val screen = metrics.bounds
        val status = metrics.windowInsets
            .getInsetsIgnoringVisibility(android.view.WindowInsets.Type.statusBars())
            .top
        val marginPx = (10 * density.density).roundToInt()
        store.saveButtonSizeDp(
            snapped,
            screen.width(),
            screen.height(),
            density.density,
            status,
            marginPx,
        )
    }

    fun persistBg(argb: Int) {
        buttonBg = argb
        store.saveButtonBgColor(argb)
    }

    fun persistFg(argb: Int) {
        buttonFg = argb
        store.saveButtonFgColor(argb)
    }

    fun persistOpacity(percent: Int) {
        val snapped = SettingsStore.snapOpacityPercent(percent)
        buttonOpacity = snapped
        store.saveButtonOpacityPercent(snapped)
    }

    // The header consumes the status-bar inset declaratively (recomputed on
    // every layout: fold/unfold, rotation). IME padding lives on each pager
    // page, so the keyboard only reshapes the visible tab, never the header.
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = ink,
    ) {
        Column(modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars)) {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Float Dictate", style = MaterialTheme.typography.headlineMedium, color = ink)
                Text(
                    if (a11yOn) "Accessibility service is on" else "Accessibility service is off",
                    color = ink,
                )
                Text(if (micGranted) "Microphone allowed" else "Microphone not allowed", color = ink)
            }
            // Settings import: a bundle from the synced folder, one
            // approval tap, then the field states reload from the store.
            ImportSection(
                store = store,
                pendingUri = pendingImportUri,
                onApplied = {
                    val reloaded = store.get()
                    apiKey = reloaded.apiKey
                    endpoint = reloaded.endpoint
                    model = reloaded.model
                    couchUrl = reloaded.couchUrl
                    couchUser = reloaded.couchUser
                    couchPassword = reloaded.couchPassword
                    couchDb = reloaded.couchDb
                },
            )

            TabRow(selectedTabIndex = pagerState.currentPage) {
                listOf("Setup", "Dictation", "Proofreading", "Button").forEachIndexed { i, label ->
                    // Content overload: the text-slot overload constrains the
                    // label's width and ellipsizes "Proofreading" at phone width.
                    Tab(
                        selected = pagerState.currentPage == i,
                        onClick = { pagerScope.launch { pagerState.animateScrollToPage(i) } },
                    ) {
                        Box(
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                label,
                                maxLines = 1,
                                style = MaterialTheme.typography.titleSmall,
                            )
                        }
                    }
                }
            }
            // Pages swipe horizontally; the pager is the single source of truth
            // for the selected tab, so the underline follows a swipe and a tab
            // tap animates the pager to the same page. Each page scrolls
            // vertically on its own and pads itself for the IME (see PageScaffold).
            HorizontalPager(state = pagerState, modifier = Modifier.weight(1f)) { page ->
                when (page) {
                    0 -> SetupTab(
                        ink = ink,
                        onSurface = onSurface,
                        onField = { field = it },
                        onShowKeyboard = {
                            val edit = field ?: return@SetupTab
                            val activity = context as? Activity ?: return@SetupTab
                            edit.requestFocus()
                            edit.post {
                                WindowCompat.getInsetsController(activity.window, edit)
                                    .show(WindowInsetsCompat.Type.ime())
                            }
                        },
                        onHideKeyboard = {
                            val edit = field ?: return@SetupTab
                            val activity = context as? Activity ?: return@SetupTab
                            WindowCompat.getInsetsController(activity.window, edit)
                                .hide(WindowInsetsCompat.Type.ime())
                            edit.clearFocus()
                        },
                        onOpenAccessibility = {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                        onAllowMicrophone = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                        onAllowNotifications = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                    )
                    1 -> DictationTab(
                        ink = ink,
                        fieldColors = fieldColors,
                        apiKey = apiKey,
                        model = model,
                        endpoint = endpoint,
                        revealKey = revealKey,
                        onApiKeyChange = {
                            apiKey = it
                            persist(key = it)
                        },
                        onModelChange = {
                            model = it
                            persist(nextModel = it)
                        },
                        onEndpointChange = {
                            endpoint = it
                            persist(nextEndpoint = it)
                        },
                        onToggleReveal = { revealKey = !revealKey },
                    )
                    2 -> ProofreadingTab(
                        ink = ink,
                        fieldColors = fieldColors,
                        proofreadModel = proofreadModel,
                        proofreadEndpoint = proofreadEndpoint,
                        editing = editing,
                        creating = creating,
                        onProofreadModelChange = {
                            proofreadModel = it
                            store.saveProofreadModel(it)
                        },
                        onProofreadEndpointChange = {
                            proofreadEndpoint = it
                            store.saveProofreadEndpoint(it)
                        },
                        couchUrl = couchUrl,
                        couchUser = couchUser,
                        couchPassword = couchPassword,
                        couchDb = couchDb,
                        revealCouchPassword = revealCouchPassword,
                        onCouchUrlChange = {
                            couchUrl = it
                            store.saveCouch(it, couchUser, couchPassword, couchDb)
                        },
                        onCouchUserChange = {
                            couchUser = it
                            store.saveCouch(couchUrl, it, couchPassword, couchDb)
                        },
                        onCouchPasswordChange = {
                            couchPassword = it
                            store.saveCouch(couchUrl, couchUser, it, couchDb)
                        },
                        onCouchDbChange = {
                            couchDb = it
                            store.saveCouch(couchUrl, couchUser, couchPassword, it)
                        },
                        onToggleCouchPassword = { revealCouchPassword = !revealCouchPassword },
                        onEdit = { editing = it },
                        onCreate = { creating = true },
                        onDismissEditor = { editing = null; creating = false },
                        editingReplacement = editingReplacement,
                        creatingReplacement = creatingReplacement,
                        onEditReplacement = { editingReplacement = it },
                        onCreateReplacement = { creatingReplacement = true },
                        onDismissReplacementEditor = { editingReplacement = null; creatingReplacement = false },
                    )
                    else -> ButtonTab(
                        ink = ink,
                        sizeDp = buttonSizeDp,
                        bgArgb = buttonBg,
                        fgArgb = buttonFg,
                        opacityPercent = buttonOpacity,
                        pickerFor = pickerFor,
                        onSize = { persistSize(it) },
                        onBg = { persistBg(it) },
                        onFg = { persistFg(it) },
                        onOpacity = { persistOpacity(it) },
                        onPickCustom = { pickerFor = it },
                    )
                }
            }
        }
    }
}

/**
 * Scroll + inset scaffold shared by every tab page. The IME inset shrinks
 * the page's scroll viewport to the space above the keyboard (the outer
 * column handles status/navigation bars), so a focused field on the visible
 * page scrolls into view instead of sitting behind the keyboard. Trailing
 * spacer keeps the last field clear of the keyboard and the mic overlay that
 * rides the keyboard's top corner.
 */
@Composable
private fun PageScaffold(
    ink: Color,
    trailingClearance: Boolean,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.ime)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        content()
        if (trailingClearance) Spacer(Modifier.height(160.dp))
    }
}

// -- Setup tab ---------------------------------------------------------------

@Composable
private fun SetupTab(
    ink: Color,
    onSurface: Color,
    onField: (EditText) -> Unit,
    onShowKeyboard: () -> Unit,
    onHideKeyboard: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onAllowMicrophone: () -> Unit,
    onAllowNotifications: () -> Unit,
) {
    PageScaffold(ink = ink, trailingClearance = true) {
        Text("Try it", style = MaterialTheme.typography.titleMedium, color = ink)
        TryField(
            onSurface = onSurface,
            onField = onField,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onShowKeyboard) { Text("Show keyboard") }
            OutlinedButton(onClick = onHideKeyboard) { Text("Hide keyboard") }
        }
        Text(
            "A mic button appears above the keyboard. Tap it, speak, and tap again. " +
                "The words go into the field you were typing in. Long-press the button " +
                "and drag it if you want it somewhere else. The button leaves when the keyboard does.",
            color = ink,
        )
        Button(onClick = onOpenAccessibility) { Text("Open accessibility settings") }
        OutlinedButton(onClick = onAllowMicrophone) {
            Text("Allow microphone")
        }
        OutlinedButton(onClick = onAllowNotifications) {
            Text("Allow notifications")
        }
        Text(
            "If the service is missing from the accessibility list, open App info, " +
                "the menu, and Allow restricted settings, then come back.",
            style = MaterialTheme.typography.bodySmall,
            color = ink,
        )
    }
}

// -- Dictation tab ------------------------------------------------------------

@Composable
private fun DictationTab(
    ink: Color,
    fieldColors: androidx.compose.material3.TextFieldColors,
    apiKey: String,
    model: String,
    endpoint: String,
    revealKey: Boolean,
    onApiKeyChange: (String) -> Unit,
    onModelChange: (String) -> Unit,
    onEndpointChange: (String) -> Unit,
    onToggleReveal: () -> Unit,
) {
    PageScaffold(ink = ink, trailingClearance = true) {
        OutlinedTextField(
            value = apiKey,
            onValueChange = onApiKeyChange,
            modifier = Modifier
                .fillMaxWidth()
                .imeAware(),
            label = { Text("Transcription API key") },
            singleLine = true,
            visualTransformation = if (revealKey) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            colors = fieldColors,
            trailingIcon = {
                TextButton(onClick = onToggleReveal) {
                    Text(if (revealKey) "Hide" else "Show")
                }
            },
        )
        OutlinedTextField(
            value = model,
            onValueChange = onModelChange,
            modifier = Modifier
                .fillMaxWidth()
                .imeAware(),
            label = { Text("Model") },
            singleLine = true,
            colors = fieldColors,
        )
        OutlinedTextField(
            value = endpoint,
            onValueChange = onEndpointChange,
            modifier = Modifier
                .fillMaxWidth()
                .imeAware(),
            label = { Text("Transcription endpoint") },
            supportingText = { Text("Empty = direct to Groq") },
            singleLine = true,
            colors = fieldColors,
        )
        var testingTranscription by remember { mutableStateOf(false) }
        var transcriptionTestResult by remember { mutableStateOf<String?>(null) }
        val dictationScope = rememberCoroutineScope()
        OutlinedButton(
            onClick = {
                testingTranscription = true
                transcriptionTestResult = null
                dictationScope.launch {
                    transcriptionTestResult = ConnectionTest.transcribe(
                        endpoint.trim().ifBlank { SettingsStore.DEFAULT_ENDPOINT },
                        apiKey,
                        model,
                    )
                    testingTranscription = false
                }
            },
            enabled = !testingTranscription && apiKey.isNotBlank(),
        ) { Text(if (testingTranscription) "Testing…" else "Test connection") }
        transcriptionTestResult?.let { result ->
            Text(
                result,
                style = MaterialTheme.typography.bodySmall,
                color = if (result.startsWith("ok")) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.error
                },
                modifier = Modifier.semantics {
                    contentDescription = "Transcription test result: $result"
                },
            )
        }
        Text(
            "Saved on this phone. Updating the app keeps them. Uninstalling removes them. " +
                "A dragged mic stays where you left it, too.",
            style = MaterialTheme.typography.bodySmall,
            color = ink,
        )
    }
}

// -- Proofreading tab ---------------------------------------------------------

@Composable
private fun ProofreadingTab(
    ink: Color,
    fieldColors: androidx.compose.material3.TextFieldColors,
    proofreadModel: String,
    proofreadEndpoint: String,
    editing: Template?,
    creating: Boolean,
    onProofreadModelChange: (String) -> Unit,
    onProofreadEndpointChange: (String) -> Unit,
    onEdit: (Template?) -> Unit,
    onCreate: () -> Unit,
    onDismissEditor: () -> Unit,
    editingReplacement: ReplacementRule?,
    creatingReplacement: Boolean,
    onEditReplacement: (ReplacementRule?) -> Unit,
    onCreateReplacement: () -> Unit,
    onDismissReplacementEditor: () -> Unit,
    couchUrl: String,
    couchUser: String,
    couchPassword: String,
    couchDb: String,
    revealCouchPassword: Boolean,
    onCouchUrlChange: (String) -> Unit,
    onCouchUserChange: (String) -> Unit,
    onCouchPasswordChange: (String) -> Unit,
    onCouchDbChange: (String) -> Unit,
    onToggleCouchPassword: () -> Unit,
) {
    val context = LocalContext.current
    val state by Templates.state.collectAsState()
    val replacements by WordReplacements.state.collectAsState()

    PageScaffold(ink = ink, trailingClearance = true) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Proofreading", style = MaterialTheme.typography.titleMedium, color = ink)
                Text(
                    "After transcription, a Groq chat model cleans the text up " +
                        "following the selected template. Proofreading is on by " +
                        "default with Basic; Off inserts the raw transcript.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("Template", style = MaterialTheme.typography.bodyMedium, color = ink)
                TemplateRow(
                    name = "Off",
                    selected = state.activeId == Templates.OFF_ID,
                    ink = ink,
                    onSelect = { Templates.setActive(context, Templates.OFF_ID) },
                )
                state.templates.forEach { template ->
                    TemplateRow(
                        name = template.name.ifBlank { template.id },
                        selected = state.activeId == template.id,
                        ink = ink,
                        onSelect = { Templates.setActive(context, template.id) },
                        onEdit = { onEdit(template) },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(onClick = onCreate) { Text("New template") }
                }
                OutlinedTextField(
                    value = proofreadModel,
                    onValueChange = onProofreadModelChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .imeAware(),
                    label = { Text("Proofread model") },
                    singleLine = true,
                    colors = fieldColors,
                )
                OutlinedTextField(
                    value = proofreadEndpoint,
                    onValueChange = onProofreadEndpointChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .imeAware(),
                    label = { Text("Proofread endpoint") },
                    singleLine = true,
                    colors = fieldColors,
                )
                Text(
                    "Templates and the selection sync through CouchDB, so they survive " +
                        "reinstalls and follow you to your other phones. Dictation works " +
                        "offline from the copy on this phone. Set your CouchDB server " +
                        "below to turn sync on.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("Sync server", style = MaterialTheme.typography.bodyMedium, color = ink)
                OutlinedTextField(
                    value = couchUrl,
                    onValueChange = onCouchUrlChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .imeAware(),
                    label = { Text("Server URL") },
                    singleLine = true,
                    colors = fieldColors,
                )
                OutlinedTextField(
                    value = couchUser,
                    onValueChange = onCouchUserChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .imeAware(),
                    label = { Text("Username") },
                    singleLine = true,
                    colors = fieldColors,
                )
                OutlinedTextField(
                    value = couchPassword,
                    onValueChange = onCouchPasswordChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .imeAware(),
                    label = { Text("Password") },
                    singleLine = true,
                    visualTransformation = if (revealCouchPassword) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    colors = fieldColors,
                    trailingIcon = {
                        TextButton(onClick = onToggleCouchPassword) {
                            Text(if (revealCouchPassword) "Hide" else "Show")
                        }
                    },
                )
                OutlinedTextField(
                    value = couchDb,
                    onValueChange = onCouchDbChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .imeAware(),
                    label = { Text("Database") },
                    singleLine = true,
                    colors = fieldColors,
                )
                var testingCouch by remember { mutableStateOf(false) }
                var couchTestResult by remember { mutableStateOf<String?>(null) }
                val tabScope = rememberCoroutineScope()
                OutlinedButton(
                    onClick = {
                        testingCouch = true
                        couchTestResult = null
                        tabScope.launch {
                            couchTestResult = ConnectionTest.couch(
                                couchUrl, couchUser, couchPassword, couchDb, Templates.DEFAULT_DB,
                            )
                            testingCouch = false
                        }
                    },
                    enabled = !testingCouch && couchUrl.isNotBlank() &&
                        couchUser.isNotBlank() && couchPassword.isNotBlank(),
                ) { Text(if (testingCouch) "Testing…" else "Test connection") }
                couchTestResult?.let { result ->
                    Text(
                        result,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (result.startsWith("ok")) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                        modifier = Modifier.semantics { contentDescription = "Connection test result: $result" },
                    )
                }
                val syncHealth by SyncHealth.state.collectAsState()
                Column {
                    Text(
                        SyncHealth.line(SyncHealth.TEMPLATES, syncHealth.templates),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics {
                            contentDescription = "Sync status templates: ${SyncHealth.line(SyncHealth.TEMPLATES, syncHealth.templates)}"
                        },
                    )
                    Text(
                        SyncHealth.line(SyncHealth.REPLACEMENTS, syncHealth.replacements),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics {
                            contentDescription = "Sync status replacements: ${SyncHealth.line(SyncHealth.REPLACEMENTS, syncHealth.replacements)}"
                        },
                    )
                }
                Text(
                    "The password is stored encrypted in this app's private data and is " +
                        "never included in device backups. Sync stays off until server URL, " +
                        "username, and password are all set.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Word replacements", style = MaterialTheme.typography.titleMedium, color = ink)
                Text(
                    "Deterministic fixes applied to every dictation before proofreading, " +
                        "even when proofreading is off. A variant is replaced only as a whole word.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                replacements.forEach { rule ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(rule.correct, style = MaterialTheme.typography.bodyMedium, color = ink, modifier = Modifier.semantics { contentDescription = "Replacement ${rule.correct}" })
                            Text(rule.variants.joinToString(", "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = { onEditReplacement(rule) }, modifier = Modifier.semantics { contentDescription = "Edit replacement ${rule.correct}" }) { Text("Edit") }
                    }
                }
                OutlinedButton(onClick = onCreateReplacement) { Text("New replacement") }
                Text(
                    "Replacements sync through CouchDB with the templates, so they survive reinstalls.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    when {
        creating -> TemplateEditorDialog(
            template = null,
            ink = ink,
            fieldColors = fieldColors,
            onDismiss = onDismissEditor,
        )
        editing != null -> TemplateEditorDialog(
            template = editing,
            ink = ink,
            fieldColors = fieldColors,
            onDismiss = onDismissEditor,
        )
    }
    when {
        creatingReplacement -> ReplacementEditorDialog(rule = null, ink = ink, fieldColors = fieldColors, onDismiss = onDismissReplacementEditor)
        editingReplacement != null -> ReplacementEditorDialog(rule = editingReplacement, ink = ink, fieldColors = fieldColors, onDismiss = onDismissReplacementEditor)
    }
}

@Composable
private fun ReplacementEditorDialog(
    rule: ReplacementRule?,
    ink: Color,
    fieldColors: androidx.compose.material3.TextFieldColors,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var correct by remember { mutableStateOf(rule?.correct.orEmpty()) }
    var variantsText by remember { mutableStateOf(rule?.variants?.joinToString("\n").orEmpty()) }
    val variants = WordReplacements.parseVariants(variantsText)
    Dialog(onDismissRequest = onDismiss) {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(if (rule == null) "New replacement" else "Edit replacement", style = MaterialTheme.typography.titleMedium, color = ink)
                    OutlinedTextField(value = correct, onValueChange = { correct = it }, modifier = Modifier.fillMaxWidth().imeAware().semantics { contentDescription = "Replacement correct term" }, label = { Text("Correct term") }, singleLine = true, colors = fieldColors)
                    OutlinedTextField(value = variantsText, onValueChange = { variantsText = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp).imeAware().semantics { contentDescription = "Replacement variants" }, label = { Text("Variants, one per line") }, minLines = 4, colors = fieldColors)
                    Text("Each variant is matched as a whole word, ignoring case, and replaced with the correct term exactly as written.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (rule != null) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { WordReplacements.deleteRule(context, rule.id); onDismiss() }) { Text("Delete") }
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    Button(onClick = { if (rule == null) WordReplacements.createRule(context, correct, variants) else WordReplacements.saveRule(context, rule, correct, variants); onDismiss() }, enabled = correct.isNotBlank() && variants.isNotEmpty()) { Text("Save") }
                }
            }
        }
    }
}

// -- Button tab ---------------------------------------------------------------

@Composable
private fun ButtonTab(
    ink: Color,
    sizeDp: Int,
    bgArgb: Int,
    fgArgb: Int,
    opacityPercent: Int,
    pickerFor: String?,
    onSize: (Int) -> Unit,
    onBg: (Int) -> Unit,
    onFg: (Int) -> Unit,
    onOpacity: (Int) -> Unit,
    onPickCustom: (String?) -> Unit,
) {
    PageScaffold(ink = ink, trailingClearance = false) {
        Text("Button appearance", style = MaterialTheme.typography.titleMedium, color = ink)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(110.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(sizeDp.dp)
                    .alpha(SettingsStore.opacityFraction(opacityPercent))
                    .background(Color(bgArgb), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_mic),
                    contentDescription = null,
                    tint = Color(fgArgb),
                    modifier = Modifier.size((sizeDp - 2 * SettingsStore.paddingDp(sizeDp)).dp),
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Button size", style = MaterialTheme.typography.bodyMedium, color = ink)
            Text(
                "$sizeDp dp",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Slider(
            value = sizeDp.toFloat(),
            onValueChange = { onSize(it.roundToInt()) },
            valueRange = SettingsStore.MIN_BUTTON_DP.toFloat()..SettingsStore.MAX_BUTTON_DP.toFloat(),
            steps = SizeSteps,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = "Mic button size" },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("${SettingsStore.MIN_BUTTON_DP}", style = MaterialTheme.typography.bodySmall, color = ink)
            Text("${SettingsStore.MAX_BUTTON_DP}", style = MaterialTheme.typography.bodySmall, color = ink)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Transparency", style = MaterialTheme.typography.bodyMedium, color = ink)
            Text(
                "$opacityPercent%",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Slider(
            value = opacityPercent.toFloat(),
            onValueChange = { onOpacity(it.roundToInt()) },
            valueRange = SettingsStore.MIN_BUTTON_OPACITY.toFloat()..SettingsStore.MAX_BUTTON_OPACITY.toFloat(),
            steps = OpacitySteps,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = "Button transparency" },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("${SettingsStore.MIN_BUTTON_OPACITY}%", style = MaterialTheme.typography.bodySmall, color = ink)
            Text("${SettingsStore.MAX_BUTTON_OPACITY}%", style = MaterialTheme.typography.bodySmall, color = ink)
        }
        Text("Background color", style = MaterialTheme.typography.bodyMedium, color = ink)
        ColorSwatchRow(
            selected = bgArgb,
            descPrefix = "Background color",
            customLabel = "Custom background",
            onPick = onBg,
            onCustom = { onPickCustom("bg") },
        )
        Text("Icon color", style = MaterialTheme.typography.bodyMedium, color = ink)
        ColorSwatchRow(
            selected = fgArgb,
            descPrefix = "Icon color",
            customLabel = "Custom icon",
            onPick = onFg,
            onCustom = { onPickCustom("fg") },
        )
        Text(
            "Changes apply right away, to this preview and the overlay on the " +
                "keyboard. Recording still turns the button red and transcribing gray.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (pickerFor != null) {
        ColorPickerDialog(
            title = if (pickerFor == "bg") "Background color" else "Icon color",
            initial = if (pickerFor == "bg") bgArgb else fgArgb,
            ink = ink,
            onDismiss = { onPickCustom(null) },
            onPick = { argb ->
                if (pickerFor == "bg") onBg(argb) else onFg(argb)
                onPickCustom(null)
            },
        )
    }
}

@Composable
private fun TemplateRow(
    name: String,
    selected: Boolean,
    ink: Color,
    onSelect: () -> Unit,
    onEdit: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onSelect() }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Text(
            name,
            style = MaterialTheme.typography.bodyMedium,
            color = ink,
            modifier = Modifier.semantics { contentDescription = "Template $name" },
        )
        Spacer(Modifier.weight(1f))
        if (onEdit != null) {
            TextButton(onClick = onEdit, modifier = Modifier.semantics { contentDescription = "Edit $name" }) {
                Text("Edit")
            }
        }
    }
}

@Composable
private fun TemplateEditorDialog(
    template: Template?,
    ink: Color,
    fieldColors: androidx.compose.material3.TextFieldColors,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var name by remember { mutableStateOf(template?.name.orEmpty()) }
    var prompt by remember { mutableStateOf(template?.prompt.orEmpty()) }
    val isBasic = template?.id == Templates.BASIC_ID
    Dialog(onDismissRequest = onDismiss) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            // Only the fields scroll (weight, fill = false: the column sizes
            // to its content and only shrinks when the dialog runs out of
            // room). The action rows below stay outside the scroll region,
            // so Save is always fully on screen without scrolling. Save
            // used to sit at the bottom of one verticalScroll column and
            // needed a scroll to reach at large font scales.
            Column(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                Text(
                    if (template == null) "New template" else "Edit template",
                    style = MaterialTheme.typography.titleMedium,
                    color = ink,
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .imeAware()
                        .semantics { contentDescription = "Template name" },
                    label = { Text("Name") },
                    singleLine = true,
                    colors = fieldColors,
                )
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp)
                        .imeAware()
                        .semantics { contentDescription = "Template prompt" },
                    label = { Text("System prompt") },
                    minLines = 5,
                    colors = fieldColors,
                )
                Text(
                    "The prompt is sent with every dictation as the system message; " +
                        "the transcript is the user message. Ask for the cleaned text " +
                        "and nothing else.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (template != null && !isBasic) {
                        TextButton(onClick = {
                            Templates.deleteTemplate(context, template.id)
                            onDismiss()
                        }) { Text("Delete") }
                        TextButton(onClick = {
                            Templates.duplicate(context, template.id)
                            onDismiss()
                        }) { Text("Duplicate") }
                    }
                    if (isBasic) {
                        TextButton(onClick = {
                            Templates.restoreBasic(context)
                            name = Templates.BASIC_NAME
                            prompt = Templates.BASIC_PROMPT
                        }) { Text("Restore factory") }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    Button(
                        onClick = {
                            val cleanName = name.trim()
                            val cleanPrompt = prompt.trim()
                            if (cleanName.isNotEmpty() && cleanPrompt.isNotEmpty()) {
                                if (template == null) {
                                    Templates.createTemplate(context, cleanName, cleanPrompt)
                                } else {
                                    Templates.saveTemplate(context, template.copy(name = cleanName, prompt = cleanPrompt))
                                }
                                onDismiss()
                            }
                        },
                        enabled = name.isNotBlank() && prompt.isNotBlank(),
                    ) { Text("Save") }
                }
            }
        }
    }
}

private val SizeSteps =
    ((SettingsStore.MAX_BUTTON_DP - SettingsStore.MIN_BUTTON_DP) / SettingsStore.BUTTON_DP_STEP) - 1
private val OpacitySteps =
    ((SettingsStore.MAX_BUTTON_OPACITY - SettingsStore.MIN_BUTTON_OPACITY) /
        SettingsStore.BUTTON_OPACITY_STEP) - 1

/** Preset swatches offered for both the background and the mic glyph. */
private val ButtonColorPresets = listOf(
    0xFF1565C0.toInt(), 0xFFC62828.toInt(), 0xFF2E7D32.toInt(), 0xFF6A1B9A.toInt(),
    0xFFEF6C00.toInt(), 0xFF00838F.toInt(), 0xFFF9A825.toInt(), 0xFF37474F.toInt(),
    0xFF000000.toInt(), 0xFFFFFFFF.toInt(),
)

private fun hex6(argb: Int): String = "%06X".format(argb and 0xFFFFFF)
@Composable
private fun ColorSwatchRow(
    selected: Int,
    descPrefix: String,
    customLabel: String,
    onPick: (Int) -> Unit,
    onCustom: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ButtonColorPresets.chunked(5).forEach { rowColors ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                rowColors.forEach { argb ->
                    ColorSwatch(argb = argb, selected = selected, descPrefix = descPrefix, onPick = onPick)
                }
            }
        }
        TextButton(onClick = onCustom) { Text(customLabel) }
    }
}

@Composable
private fun ColorSwatch(argb: Int, selected: Int, descPrefix: String, onPick: (Int) -> Unit) {
    val isSelected = argb == selected
    Box(
        modifier = Modifier
            .size(38.dp)
            .background(Color(argb), CircleShape)
            .border(
                width = if (isSelected) 3.dp else 1.dp,
                color = if (isSelected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outline
                },
                shape = CircleShape,
            )
            .clickable { onPick(argb) }
            .semantics { contentDescription = "$descPrefix #${hex6(argb)}" },
    )
}

@Composable
private fun ColorPickerDialog(
    title: String,
    initial: Int,
    ink: Color,
    onDismiss: () -> Unit,
    onPick: (Int) -> Unit,
) {
    var red by remember { mutableIntStateOf(android.graphics.Color.red(initial)) }
    var green by remember { mutableIntStateOf(android.graphics.Color.green(initial)) }
    var blue by remember { mutableIntStateOf(android.graphics.Color.blue(initial)) }
    val argb = android.graphics.Color.rgb(red, green, blue)
    Dialog(onDismissRequest = onDismiss) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = ink)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(64.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .background(Color(argb), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_mic),
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }
                ChannelSlider("Red", red, ink) { red = it }
                ChannelSlider("Green", green, ink) { green = it }
                ChannelSlider("Blue", blue, ink) { blue = it }
                Text("#${hex6(argb)}", style = MaterialTheme.typography.bodyMedium, color = ink)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    Button(onClick = { onPick(argb) }) { Text("OK") }
                }
            }
        }
    }
}

@Composable
private fun ChannelSlider(label: String, value: Int, ink: Color, onValue: (Int) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = ink)
        Slider(
            value = value.toFloat(),
            onValueChange = { onValue(it.roundToInt()) },
            valueRange = 0f..255f,
            modifier = Modifier
                .weight(1f)
                .semantics { contentDescription = "Custom $label value" },
        )
        Text("$value", style = MaterialTheme.typography.bodyMedium, color = ink)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TryField(onSurface: Color, onField: (EditText) -> Unit) {
    val requester = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    var focused by remember { mutableStateOf(false) }
    var heightPx by remember { mutableFloatStateOf(0f) }
    val extraPx = with(LocalDensity.current) { FieldClearance.toPx() }
    val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
    val hintColor = onSurface.copy(alpha = 0.6f)
    LaunchedEffect(imeBottom, focused, heightPx) {
        if (focused && imeBottom > 0) requester.bringAboveKeyboard(heightPx, extraPx)
    }
    AndroidView(
        modifier = Modifier
            .fillMaxWidth()
            .height(96.dp)
            .bringIntoViewRequester(requester)
            .onGloballyPositioned { heightPx = it.size.height.toFloat() },
        factory = { ctx ->
            EditText(ctx).apply {
                hint = "Text field"
                textSize = 18f
                setPadding(24, 24, 24, 24)
                setOnFocusChangeListener { _, hasFocus ->
                    focused = hasFocus
                    if (hasFocus) scope.launch { requester.bringAboveKeyboard(heightPx, extraPx) }
                }
                onField(this)
            }
        },
        update = { edit ->
            edit.setTextColor(onSurface.toArgb())
            edit.setHintTextColor(hintColor.toArgb())
        },
    )
}

/** Space kept between a focused field and the keyboard, clear of the mic. */
private val FieldClearance = 96.dp

/**
 * Ask the scroll parent to show this node plus [extraPx] below it, so the
 * cursor and the bottom edge sit above the keyboard instead of on it.
 */
@OptIn(ExperimentalFoundationApi::class)
private suspend fun BringIntoViewRequester.bringAboveKeyboard(heightPx: Float, extraPx: Float) {
    if (heightPx <= 0f) {
        bringIntoView()
    } else {
        bringIntoView(Rect(0f, 0f, 1f, heightPx + extraPx))
    }
}

/** Scroll this field above the keyboard when it is focused or the IME inset changes. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.imeAware(): Modifier {
    val requester = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    var focused by remember { mutableStateOf(false) }
    var heightPx by remember { mutableFloatStateOf(0f) }
    val extraPx = with(LocalDensity.current) { FieldClearance.toPx() }
    val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
    LaunchedEffect(imeBottom, focused, heightPx) {
        if (focused && imeBottom > 0) requester.bringAboveKeyboard(heightPx, extraPx)
    }
    return this
        .onGloballyPositioned { heightPx = it.size.height.toFloat() }
        .bringIntoViewRequester(requester)
        .onFocusChanged {
            focused = it.isFocused
            if (it.isFocused) scope.launch { requester.bringAboveKeyboard(heightPx, extraPx) }
        }
}
