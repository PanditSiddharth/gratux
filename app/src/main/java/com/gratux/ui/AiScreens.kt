package com.gratux.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratux.ai.AiApproval
import com.gratux.ai.AiChatState
import com.gratux.ai.AiClient
import com.gratux.ai.AiMessage
import com.gratux.ai.AiPrompts
import com.gratux.ai.AiProviderSpec
import com.gratux.ai.AiProviders
import com.gratux.ai.AiRole
import com.gratux.ai.AiSettings
import com.gratux.ai.AiUiMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Bg = Color(0xFF1E1E1E)
private val Panel = Color(0xFF252526)
private val Bar = Color(0xFF3C3C3C)
private val Fg = Color(0xFFD4D4D4)
private val Muted = Color(0xFF858585)
private val Accent = Color(0xFF007ACC)
private val Danger = Color(0xFFF48771)

// ====================================================================== chat panel

@Composable
fun AiPanel(
    chat: AiChatState,
    settings: AiSettings,
    onOpenSettings: () -> Unit,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var promptMenu by remember { mutableStateOf(false) }
    var modeMenu by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val provider = settings.chatProvider
    val spec = AiProviders.byId(provider)

    LaunchedEffect(chat.messages.size, chat.busy, chat.pendingApproval) {
        if (chat.messages.isNotEmpty()) listState.animateScrollToItem(chat.messages.lastIndex)
    }

    Surface(color = Bg, modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // A landscape phone has little height once the keyboard is open. Drop the
            // explanatory text and move the quick prompts into the header so the
            // conversation itself uses the whole screen. Portrait keeps the old layout.
            val compact = maxWidth > maxHeight || maxHeight < 480.dp
            Column(Modifier.fillMaxSize()) {
                // top bar
                Surface(color = Bar) {
                    Row(
                        Modifier.fillMaxWidth().height(if (compact) 40.dp else 46.dp).padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onClose) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
                        }
                        Icon(Icons.Filled.AutoAwesome, null, tint = Color(0xFFC586C0), modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        ProviderPicker(settings, Modifier.weight(1f))
                        if (compact) {
                            Box {
                                TextButton(
                                    onClick = { modeMenu = true },
                                    contentPadding = PaddingValues(horizontal = 6.dp),
                                ) { Text(if (chat.agentMode) "Agent" else "Chat", color = Color.White, fontSize = 11.sp) }
                                DropdownMenu(expanded = modeMenu, onDismissRequest = { modeMenu = false }) {
                                    DropdownMenuItem(
                                        text = { Text("Chat", fontSize = 13.sp) },
                                        onClick = { chat.agentMode = false; modeMenu = false },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Agent", fontSize = 13.sp) },
                                        onClick = { chat.agentMode = true; modeMenu = false },
                                    )
                                }
                            }
                            Box {
                                TextButton(
                                    onClick = { promptMenu = true },
                                    contentPadding = PaddingValues(horizontal = 6.dp),
                                ) { Text("Prompts", color = Color.White, fontSize = 11.sp) }
                                DropdownMenu(expanded = promptMenu, onDismissRequest = { promptMenu = false }) {
                                    AiPrompts.quick.forEach { q ->
                                        DropdownMenuItem(
                                            text = { Text(q.label, fontSize = 13.sp) },
                                            enabled = !chat.busy,
                                            onClick = {
                                                promptMenu = false
                                                chat.agentMode = q.agent
                                                chat.send(scope, q.prompt)
                                            },
                                        )
                                    }
                                }
                            }
                        }
                        IconButton(onClick = { chat.clear() }) {
                            Icon(Icons.Filled.DeleteSweep, "Clear chat", tint = Color.White)
                        }
                        IconButton(onClick = onOpenSettings) {
                            Icon(Icons.Filled.Settings, "AI settings", tint = Color.White)
                        }
                    }
                }

                // mode switch: in landscape it moves into the header so the conversation
                // keeps the height that the soft keyboard leaves.
                if (!compact) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = !chat.agentMode,
                            onClick = { chat.agentMode = false },
                            label = { Text("Chat", fontSize = 12.sp) },
                        )
                        FilterChip(
                            selected = chat.agentMode,
                            onClick = { chat.agentMode = true },
                            label = { Text("Agent", fontSize = 12.sp) },
                        )
                        Text(
                            if (chat.agentMode) "Can read, edit files & run commands (asks first)" else "Answers only, never touches files",
                            color = Muted, fontSize = 10.sp, modifier = Modifier.weight(1f),
                        )
                    }
                }

                // messages
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (chat.messages.isEmpty()) {
                        EmptyState(spec?.label ?: provider, settings.isConfigured(provider), onOpenSettings)
                    } else {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                horizontal = if (compact) 16.dp else 8.dp,
                                vertical = 8.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(chat.messages, key = { it.id }) { MessageItem(it) }
                            if (chat.busy && chat.pendingApproval == null) {
                                item(key = "thinking") {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Accent)
                                        Spacer(Modifier.width(8.dp))
                                        Text("Thinking…", color = Muted, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }

                chat.pendingApproval?.let { ApprovalCard(it) }

                // quick prompts (portrait only; in landscape they live in the header menu)
                if (!compact) {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        AiPrompts.quick.forEach { q ->
                            AssistChip(
                                onClick = {
                                    chat.agentMode = q.agent
                                    chat.send(scope, q.prompt)
                                },
                                enabled = !chat.busy,
                                label = { Text(q.label.substringBefore(" in ").substringBefore(" for "), fontSize = 11.sp) },
                            )
                        }
                    }
                }

                // input
                Row(
                    Modifier.fillMaxWidth().padding(if (compact) 6.dp else 8.dp),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        placeholder = {
                            Text(if (chat.agentMode) "Tell the agent what to build or fix…" else "Ask about your code…", fontSize = 13.sp)
                        },
                        textStyle = TextStyle(color = Fg, fontSize = 14.sp),
                        maxLines = if (compact) 3 else 5,
                        modifier = Modifier.weight(1f),
                    )
                    if (chat.busy) {
                        FilledIconButton(onClick = { chat.cancel() }) {
                            Icon(Icons.Filled.Stop, "Stop")
                        }
                    } else {
                        FilledIconButton(
                            onClick = {
                                val text = input.trim()
                                if (text.isNotEmpty()) {
                                    input = ""
                                    chat.send(scope, text)
                                }
                            },
                            enabled = input.isNotBlank(),
                        ) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProviderPicker(settings: AiSettings, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    val id = settings.chatProvider
    val spec = AiProviders.byId(id)
    Box(modifier) {
        TextButton(onClick = { open = true }, contentPadding = PaddingValues(horizontal = 6.dp)) {
            Text(
                "${spec?.label ?: id} · ${settings.model(id)}",
                color = Color.White, fontSize = 12.sp, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            AiProviders.all.forEach { p ->
                DropdownMenuItem(
                    text = {
                        Text(
                            p.label + if (settings.isConfigured(p.id)) "" else "  (not set up)",
                            fontSize = 13.sp,
                            color = if (settings.isConfigured(p.id)) Color.Unspecified else Muted,
                        )
                    },
                    onClick = {
                        settings.chatProvider = p.id
                        open = false
                    },
                )
            }
        }
    }
}

@Composable
private fun EmptyState(provider: String, configured: Boolean, onOpenSettings: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Filled.AutoAwesome, null, tint = Color(0xFFC586C0), modifier = Modifier.size(36.dp))
        Spacer(Modifier.height(10.dp))
        Text("Gratux AI", color = Fg, fontSize = 18.sp)
        Spacer(Modifier.height(6.dp))
        Text(
            if (configured) "Using $provider. Ask a question, or switch to Agent mode to let the AI edit files and run commands."
            else "Add an API key for $provider (or pick another provider) to get started.",
            color = Muted, fontSize = 12.sp,
        )
        if (!configured) {
            Spacer(Modifier.height(12.dp))
            Button(onClick = onOpenSettings) { Text("Open AI settings") }
        }
    }
}

@Composable
private fun MessageItem(m: AiUiMessage) {
    when (m.role) {
        AiRole.USER -> BoxWithConstraints(Modifier.fillMaxWidth()) {
            // A fixed 520dp cap looked like a narrow phone column in landscape. Let a user
            // bubble grow with the available width, but keep a readable margin on tablets.
            val bubbleWidth = minOf(maxWidth * 0.85f, 720.dp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Surface(color = Color(0xFF264F78), shape = RoundedCornerShape(10.dp), modifier = Modifier.widthIn(max = bubbleWidth)) {
                    SelectionContainer {
                        Text(m.text, color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(10.dp))
                    }
                }
            }
        }
        AiRole.ASSISTANT -> Surface(color = Panel, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                MessageBody(m.text)
            }
        }
        AiRole.TOOL -> Text(
            m.text, color = Muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace,
            modifier = Modifier.fillMaxWidth().background(Color(0xFF181818), RoundedCornerShape(6.dp)).padding(8.dp),
        )
        AiRole.ERROR -> Text(m.text, color = Danger, fontSize = 12.sp, modifier = Modifier.fillMaxWidth().padding(4.dp))
    }
}

/** Renders text with ``` fenced blocks as copyable code boxes. */
@Composable
private fun MessageBody(text: String) {
    val clipboard = LocalClipboardManager.current
    val segments = text.split("```")
    segments.forEachIndexed { index, segment ->
        if (index % 2 == 0) {
            if (segment.isNotBlank()) {
                SelectionContainer {
                    Text(parseMarkdown(segment.trim()), color = Fg, fontSize = 13.sp)
                }
            }
        } else {
            val lang = segment.substringBefore('\n', "").trim()
            val code = (if (segment.contains('\n')) segment.substringAfter('\n') else segment).trimEnd()
            Column(Modifier.fillMaxWidth().background(Color(0xFF181818), RoundedCornerShape(6.dp))) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(lang.ifBlank { "code" }, color = Muted, fontSize = 10.sp, modifier = Modifier.weight(1f))
                    IconButton(onClick = { clipboard.setText(AnnotatedString(code)) }, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Filled.ContentCopy, "Copy", tint = Muted, modifier = Modifier.size(14.dp))
                    }
                }
                Text(
                    code, color = Color(0xFF00C853), fontSize = 12.sp, fontFamily = FontFamily.Monospace,
                    modifier = Modifier.horizontalScroll(rememberScrollState()).padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
                )
            }
        }
    }
}

/** Converts simple Markdown (**bold**, *italic*, `code`) into Compose AnnotatedString. */
private fun parseMarkdown(text: String): AnnotatedString {
    return buildAnnotatedString {
        var i = 0
        while (i < text.length) {
            when {
                // **bold**
                text.startsWith("**", i) -> {
                    val end = text.indexOf("**", i + 2)
                    if (end != -1) {
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                            append(text.substring(i + 2, end))
                        }
                        i = end + 2
                    } else {
                        append(text[i])
                        i++
                    }
                }
                // *italic*
                text.startsWith("*", i) -> {
                    val end = text.indexOf("*", i + 1)
                    if (end != -1 && !text.startsWith("**", i)) {
                        withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                            append(text.substring(i + 1, end))
                        }
                        i = end + 1
                    } else {
                        append(text[i])
                        i++
                    }
                }
                // `inline code`
                text.startsWith("`", i) -> {
                    val end = text.indexOf("`", i + 1)
                    if (end != -1) {
                        withStyle(SpanStyle(fontFamily = FontFamily.Monospace, color = Color(0xFF00C853), background = Color(0xFF2D2D2D))) {
                            append(" ${text.substring(i + 1, end)} ")
                        }
                        i = end + 1
                    } else {
                        append(text[i])
                        i++
                    }
                }
                else -> {
                    append(text[i])
                    i++
                }
            }
        }
    }
}

@Composable
private fun ApprovalCard(request: AiApproval) {
    Surface(color = Color(0xFF3A3326), modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), shape = RoundedCornerShape(8.dp)) {
        Column(Modifier.padding(10.dp)) {
            Text("Agent wants to: ${request.title}", color = Color(0xFFE5C07B), fontSize = 13.sp)
            Spacer(Modifier.height(6.dp))
            Text(
                request.detail, color = Fg, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 14,
                modifier = Modifier.fillMaxWidth().background(Color(0xFF181818)).padding(6.dp),
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { request.result.complete(true) }) { Text("Allow") }
                OutlinedButton(onClick = { request.result.complete(false) }) { Text("Deny") }
            }
        }
    }
}

// ====================================================================== settings

@Composable
fun AiSettingsScreen(settings: AiSettings, onClose: () -> Unit) {
    Surface(color = Bg, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Surface(color = Bar) {
                Row(
                    Modifier.fillMaxWidth().height(46.dp).padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
                    }
                    Text("AI settings", color = Color.White, fontSize = 15.sp)
                }
            }
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item { SectionTitle("Inline autocomplete") }
                item { AutocompleteSection(settings) }
                item { SectionTitle("Agent") }
                item {
                    SwitchRow(
                        "Include open file as context", "Sends the file you are editing with each request.",
                        settings.includeFile,
                    ) { settings.includeFile = it }
                }
                item {
                    SwitchRow(
                        "Auto-approve agent actions",
                        "Skips the Allow/Deny prompt for file edits and shell commands. Only enable this if you trust the model and project.",
                        settings.autoApprove,
                    ) { settings.autoApprove = it }
                }
                item { SectionTitle("Providers") }
                item {
                    Text(
                        "API keys are stored privately on this device and sent only to the provider you choose. " +
                            "Base URL and model can be changed for any provider.",
                        color = Muted, fontSize = 11.sp,
                    )
                }
                items(AiProviders.all, key = { it.id }) { ProviderCard(it, settings) }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text.uppercase(), color = Accent, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(8.dp)).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Fg, fontSize = 13.sp)
            Text(subtitle, color = Muted, fontSize = 11.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun AutocompleteSection(settings: AiSettings) {
    var provider by remember(settings.revision) { mutableStateOf(settings.completionProviderRaw) }
    var model by remember(settings.revision) { mutableStateOf(settings.completionModelRaw) }
    var menu by remember { mutableStateOf(false) }
    val effective = settings.completionProvider
    val spec = AiProviders.byId(effective)

    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(8.dp)).padding(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("AI completions in the editor", color = Fg, fontSize = 13.sp)
                Text(
                    "Suggestions appear in the completion list marked “AI”. Sends code near your cursor to the provider.",
                    color = Muted, fontSize = 11.sp,
                )
            }
            Switch(checked = settings.completionEnabled, onCheckedChange = { settings.completionEnabled = it })
        }
        Spacer(Modifier.height(8.dp))
        Text("Provider for completions", color = Muted, fontSize = 11.sp)
        Box {
            OutlinedButton(onClick = { menu = true }) {
                Text(
                    if (provider.isBlank()) "Same as chat (${spec?.label ?: effective})" else spec?.label ?: provider,
                    fontSize = 12.sp,
                )
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text("Same as chat", fontSize = 13.sp) },
                    onClick = { settings.completionProviderRaw = ""; menu = false },
                )
                AiProviders.all.forEach { p ->
                    DropdownMenuItem(
                        text = { Text(p.label, fontSize = 13.sp) },
                        onClick = { settings.completionProviderRaw = p.id; menu = false },
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = model,
            onValueChange = { model = it; settings.completionModelRaw = it },
            label = { Text("Completion model (optional, pick a fast one)", fontSize = 11.sp) },
            placeholder = { Text(settings.model(effective), fontSize = 12.sp) },
            singleLine = true,
            textStyle = TextStyle(color = Fg, fontSize = 13.sp),
            modifier = Modifier.fillMaxWidth(),
        )
        if (settings.completionEnabled && !settings.completionActive) {
            Spacer(Modifier.height(6.dp))
            Text("Add an API key for ${spec?.label ?: effective} below to activate autocomplete.", color = Danger, fontSize = 11.sp)
        }
    }
}

@Composable
private fun ProviderCard(spec: AiProviderSpec, settings: AiSettings) {
    val scope = rememberCoroutineScope()
    var expanded by remember { mutableStateOf(false) }
    var key by remember(spec.id) { mutableStateOf(settings.apiKey(spec.id)) }
    var url by remember(spec.id) { mutableStateOf(settings.baseUrl(spec.id)) }
    var model by remember(spec.id) { mutableStateOf(settings.model(spec.id)) }
    var keyError by remember(spec.id) { mutableStateOf(AiSettings.keyProblem(settings.apiKey(spec.id))) }
    var urlError by remember(spec.id) {
        mutableStateOf(AiSettings.fieldProblem(settings.baseUrl(spec.id), "Base URL", AiSettings.MAX_URL_LENGTH))
    }
    var modelError by remember(spec.id) {
        mutableStateOf(AiSettings.fieldProblem(settings.model(spec.id), "Model", AiSettings.MAX_MODEL_LENGTH))
    }
    var testing by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val configured = settings.isConfigured(spec.id)
    val isChat = settings.chatProvider == spec.id

    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(8.dp))) {
        Row(
            Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(spec.label, color = Fg, fontSize = 14.sp)
                Text(
                    when {
                        isChat -> "In use for chat & agent"
                        configured -> "Ready"
                        spec.needsKey -> "No API key"
                        else -> "Not configured"
                    },
                    color = if (configured) Color(0xFF6A9955) else Muted, fontSize = 11.sp,
                )
            }
            Text(if (expanded) "▲" else "▼", color = Muted, fontSize = 11.sp)
        }
        if (expanded) {
            Column(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (spec.note.isNotBlank()) Text(spec.note, color = Muted, fontSize = 11.sp)
                OutlinedTextField(
                    value = key,
                    onValueChange = { raw ->
                        // Never let a pasted chat export or multi-line text reach the request
                        // header. The old build accepted it and failed with "Unexpected char 0x0a".
                        val cleaned = AiSettings.stripBearer(AiSettings.cleanSingleLine(raw))
                        val problem = AiSettings.keyProblem(cleaned)
                        if (problem == null) {
                            key = cleaned
                            keyError = null
                            settings.setApiKey(spec.id, cleaned)
                        } else {
                            keyError = problem
                        }
                    },
                    label = { Text(if (spec.needsKey) "API key" else "API key (optional)", fontSize = 11.sp) },
                    singleLine = true,
                    isError = keyError != null,
                    visualTransformation = PasswordVisualTransformation(),
                    textStyle = TextStyle(color = Fg, fontSize = 13.sp),
                    modifier = Modifier.fillMaxWidth(),
                )
                keyError?.let { Text(it, color = Danger, fontSize = 11.sp) }
                OutlinedTextField(
                    value = url,
                    onValueChange = { raw ->
                        val cleaned = AiSettings.cleanSingleLine(raw)
                        val problem = AiSettings.fieldProblem(cleaned, "Base URL", AiSettings.MAX_URL_LENGTH)
                        if (problem == null) {
                            url = cleaned
                            urlError = null
                            settings.setBaseUrl(spec.id, cleaned)
                        } else {
                            urlError = problem
                        }
                    },
                    label = { Text("Base URL", fontSize = 11.sp) },
                    singleLine = true,
                    isError = urlError != null,
                    textStyle = TextStyle(color = Fg, fontSize = 13.sp, fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth(),
                )
                urlError?.let { Text(it, color = Danger, fontSize = 11.sp) }
                OutlinedTextField(
                    value = model,
                    onValueChange = { raw ->
                        val cleaned = AiSettings.cleanSingleLine(raw)
                        val problem = AiSettings.fieldProblem(cleaned, "Model", AiSettings.MAX_MODEL_LENGTH)
                        if (problem == null) {
                            model = cleaned
                            modelError = null
                            settings.setModel(spec.id, cleaned)
                        } else {
                            modelError = problem
                        }
                    },
                    label = { Text("Model", fontSize = 11.sp) },
                    singleLine = true,
                    isError = modelError != null,
                    textStyle = TextStyle(color = Fg, fontSize = 13.sp, fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth(),
                )
                modelError?.let { Text(it, color = Danger, fontSize = 11.sp) }
                if (spec.suggestedModels.isNotEmpty()) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        spec.suggestedModels.forEach { m ->
                            SuggestionChip(
                                onClick = {
                                    model = m
                                    modelError = null
                                    settings.setModel(spec.id, m)
                                },
                                label = { Text(m, fontSize = 10.sp) },
                            )
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        enabled = !testing && keyError == null && urlError == null && modelError == null,
                        onClick = {
                            testing = true
                            status = null
                            scope.launch {
                                status = withContext(Dispatchers.IO) {
                                    runCatching {
                                        AiClient.complete(
                                            settings, spec.id, settings.model(spec.id),
                                            "You are a connection test.",
                                            listOf(AiMessage("user", "Reply with the single word OK.")),
                                            maxTokens = 256, timeoutMs = 30_000,
                                        )
                                    }.fold(
                                        { "✓ Connected" + if (it.isNotBlank()) ": ${it.trim().take(40)}" else "" },
                                        { "✗ ${it.message}" },
                                    )
                                }
                                testing = false
                            }
                        },
                    ) { Text(if (testing) "Testing…" else "Test", fontSize = 12.sp) }
                    OutlinedButton(
                        enabled = configured && !isChat,
                        onClick = { settings.chatProvider = spec.id },
                    ) { Text("Use for chat", fontSize = 12.sp) }
                    if (key.isNotBlank() || settings.apiKey(spec.id).isNotBlank()) {
                        TextButton(
                            onClick = {
                                key = ""
                                keyError = null
                                settings.setApiKey(spec.id, "")
                            },
                        ) { Text("Clear key", fontSize = 11.sp) }
                    }
                }
                status?.let {
                    Text(it, color = if (it.startsWith("✓")) Color(0xFF6A9955) else Danger, fontSize = 11.sp)
                }
            }
        }
    }
}
