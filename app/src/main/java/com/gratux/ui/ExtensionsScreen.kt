package com.gratux.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratux.editor.LanguageExtensions
import com.gratux.editor.LspManager
import com.gratux.extensions.ExtensionInstaller
import com.gratux.extensions.ExtensionManifest
import com.gratux.extensions.ExtensionPaths
import com.gratux.extensions.ExtensionRegistryProvider
import com.gratux.extensions.ExtensionRuntime
import com.gratux.extensions.ExtensionStore
import com.gratux.extensions.InstalledExtension
import com.gratux.extensions.ManifestParser
import com.gratux.extensions.Permissions
import com.gratux.extensions.RegistryExtension
import com.gratux.extensions.Versions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val BG = Color(0xFF1E1E1E)
private val PANEL = Color(0xFF252526)
private val BAR = Color(0xFF3C3C3C)
private val TEXT = Color(0xFFD4D4D4)
private val MUTED = Color(0xFF9A9A9A)

/**
 * The Extensions page: browse the registry, install/update/uninstall,
 * enable/disable, and inspect versions and permissions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExtensionsScreen(
    registry: ExtensionRegistryProvider,
    installer: ExtensionInstaller,
    store: ExtensionStore,
    paths: ExtensionPaths,
    runtime: ExtensionRuntime,
    languageExtensions: LanguageExtensions,
    lsp: LspManager,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(0) }
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf<String?>(null) }
    var catalogue by remember { mutableStateOf<List<RegistryExtension>?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf(0f) }
    var details by remember { mutableStateOf<String?>(null) }
    var confirmInstall by remember { mutableStateOf<RegistryExtension?>(null) }
    var installed by remember { mutableStateOf(store.all()) }

    fun refresh() {
        installed = store.all()
        runtime.ui.extensionsRevision++
    }

    // Language server state per extension id: no entry = idle, otherwise a status line shown in its row.
    var serverMsg by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    fun setServerMsg(id: String, msg: String?) {
        serverMsg = if (msg == null) serverMsg - id else serverMsg + (id to msg)
    }

    /** Installs the language servers an extension declares (Node.js first if needed); progress shows in its row. */
    fun runServerSetup(extId: String, raw: org.json.JSONObject) {
        scope.launch {
            setServerMsg(extId, "Setting up language server…")
            val code = withContext(Dispatchers.IO) {
                languageExtensions.setupForExtension(extId, raw) { line ->
                    line.trim().takeIf { it.isNotEmpty() }?.let { setServerMsg(extId, "Setting up: ${it.take(70)}") }
                }
            }
            setServerMsg(extId, if (code == 0) null else "Language server setup failed (exit $code)")
            refresh()
        }
    }

    /** After an install: reload once, then install the language servers the package declares. */
    fun afterInstall(name: String, res: ExtensionInstaller.Result) {
        notice = "$name ${res.installed.version} installed"
        runtime.reload()
        if (res.manifest.raw.optJSONObject("contributes")?.optJSONArray("languageServers") != null) {
            tab = 1
            runServerSetup(res.manifest.id, res.manifest.raw)
        }
    }

    fun refreshCatalogue() {
        scope.launch {
            refreshing = true
            loadError = null
            val result = runCatching { withContext(Dispatchers.IO) { registry.list() } }
            result.onSuccess { catalogue = it }
                .onFailure { loadError = "Could not read the registry: ${it.message}" }
            refreshing = false
        }
    }

    androidx.compose.runtime.LaunchedEffect(registry) { refreshCatalogue() }

    val categories = remember(catalogue) {
        catalogue?.flatMap { it.categories }?.distinct()?.sorted() ?: emptyList()
    }
    val filtered = remember(catalogue, query, category) {
        catalogue.orEmpty().filter { entry ->
            (category == null || category in entry.categories) &&
            (query.isBlank() || (listOf(entry.name, entry.id, entry.description, entry.publisher) + entry.categories)
                    .any { it.contains(query, ignoreCase = true) })
        }
    }

    Column(Modifier.fillMaxSize().background(BG)) {
        Surface(color = BAR) {
            Row(
                Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                }
                Text("Extensions", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                Text(
                    "${catalogue?.size ?: "…"} listed · ${installed.size} installed",
                    color = Color(0xFFBBBBBB),
                    fontSize = 11.sp,
                )
                IconButton(onClick = ::refreshCatalogue, enabled = !refreshing) {
                    if (refreshing) {
                        CircularProgressIndicator(modifier = Modifier.width(18.dp).height(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Filled.Refresh, contentDescription = "Refresh marketplace", tint = Color.White)
                    }
                }
            }
        }

        TabRow(selectedTabIndex = tab, containerColor = Color(0xFF2D2D2D), contentColor = Color.White) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Browse", fontSize = 12.sp) })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Installed", fontSize = 12.sp) })
        }

        notice?.let { message ->
            GratuxNoticeBanner(message = message, onDismiss = { notice = null })
        }
        loadError?.let { message ->
            GratuxErrorBanner(message = message, onDismiss = { loadError = null })
        }

        if (busy != null) {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            Text(busy ?: "", color = MUTED, fontSize = 10.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp))
        }

        if (tab == 0) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search extensions", fontSize = 12.sp) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
            )
            if (categories.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FilterChip(
                        selected = category == null,
                        onClick = { category = null },
                        label = { Text("All", fontSize = 11.sp) },
                    )
                    categories.forEach { item ->
                        FilterChip(
                            selected = category == item,
                            onClick = { category = if (category == item) null else item },
                            label = { Text(item, fontSize = 11.sp) },
                        )
                    }
                }
            }

            val list = catalogue
            if (list == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.width(24.dp).height(24.dp))
                }
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    if (filtered.isEmpty()) {
                        item {
                            Text(
                                if (query.isBlank() && category == null) "No extensions are published yet."
                                else "No extensions match this search.",
                                color = MUTED,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    }
                    items(filtered, key = { it.id }) { entry ->
                        val record = installed.firstOrNull { it.id == entry.id }
                        val expanded = details == entry.id
                        RegistryRow(
                            entry = entry,
                            record = record,
                            expanded = expanded,
                            onToggleDetails = { details = if (expanded) null else entry.id },
                            onInstall = { confirmInstall = entry },
                            onUninstall = {
                                scope.launch {
                                    busy = "Uninstalling ${entry.name}…"
                                    val ok = withContext(Dispatchers.IO) { installer.uninstall(entry.id) }
                                    busy = null
                                    notice = if (ok) "${entry.name} uninstalled" else "Could not uninstall ${entry.name}"
                                    runtime.reload()
                                    refresh()
                                }
                            },
                            onOpen = {
                                scope.launch {
                                    busy = "Installing ${entry.name}…"
                                    progress = 0.25f
                                    val result = runCatching {
                                        withContext(Dispatchers.IO) { installer.installFromRegistry(registry, entry) }
                                    }
                                    progress = 1f
                                    busy = null
                                    result.fold(
                                        onSuccess = { afterInstall(entry.name, it) },
                                        onFailure = { notice = "Install failed: ${it.message}" },
                                    )
                                    refresh()
                                }
                            },
                        )
                    }
                }
            }
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                if (installed.isEmpty()) {
                    item {
                        Text(
                            "No extensions installed yet. Browse the catalogue or install a .gxp package from the toolbar.",
                            color = MUTED,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
                items(installed, key = { it.id }) { record ->
                    val suppressNotif = remember { mutableStateOf(false) }
                    val mf = runCatching { ManifestParser.parse(paths.packageDir(record.id)) }.getOrNull()
                    val ids = mf?.let { serverIdsOf(it.raw) }.orEmpty()
                    InstalledRow(
                        record = record,
                        manifest = mf,
                        serverIds = ids,
                        serverReady = ids.isNotEmpty() && ids.all { id -> lsp.spec(id)?.let { lsp.isInstalled(it) } == true },
                        serverMessage = serverMsg[record.id],
                        onSetupServer = { mf?.let { runServerSetup(record.id, it.raw) } },
                        onToggle = { enabled ->
                            installer.setEnabled(record.id, enabled)
                            runtime.reload()
                            refresh()
                        },
                        onRevoke = { permission ->
                            installer.revoke(record.id, permission)
                            runtime.reload()
                            refresh()
                        },
                        onUninstall = {
                            scope.launch {
                                withContext(Dispatchers.IO) { installer.uninstall(record.id) }
                                runtime.reload()
                                refresh()
                                notice = "${record.id} uninstalled"
                            }
                        },
                        suppressNotifications = suppressNotif.value,
                        onSuppressNotifyChanged = { suppressNotif.value = it },
                    )
                }
            }
        }
    }

    confirmInstall?.let { entry ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmInstall = null },
            title = { Text("Install ${entry.name}?") },
            text = {
                Column {
                    Text("Version ${entry.version} by ${entry.publisher}", fontSize = 12.sp)
                    if (!entry.verified) {
                        Text("Unverified publisher", color = Color(0xFFDCDCAA), fontSize = 11.sp)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("Permissions", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    if (entry.permissions.isEmpty()) {
                        Text("No permissions requested.", fontSize = 11.sp, color = TEXT)
                    } else {
                        entry.permissions.forEach { permission ->
                            val spec = Permissions.byId[permission]
                            Text(
                                "• ${spec?.label ?: permission}" +
                                    if (spec?.dangerous == true) "  (sensitive)" else "",
                                fontSize = 11.sp,
                                color = if (spec?.dangerous == true) Color(0xFFDCDCAA) else TEXT,
                            )
                        }
                    }
                    Text(
                        "Sensitive permissions are requested only when the extension first uses them.",
                        fontSize = 10.sp,
                        color = MUTED,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                        val target = entry
                        confirmInstall = null
                        scope.launch {
                            busy = "Installing ${target.name}…"
                            progress = 0.25f
                            val result = runCatching {
                                withContext(Dispatchers.IO) { installer.installFromRegistry(registry, target) }
                            }
                            progress = 1f
                            busy = null
                            result.fold(
                                onSuccess = { afterInstall(target.name, it) },
                                onFailure = { notice = "Install failed: ${it.message}" },
                            )
                            refresh()
                        }
                    }) { Text("Install") }
            },
            dismissButton = { TextButton(onClick = { confirmInstall = null }) { Text("Cancel") } },
        )
    }
}

/** Inline success/notice banner, styled to match the Gratux dark theme. */
@Composable
fun GratuxNoticeBanner(message: String, onDismiss: () -> Unit) {
    Surface(color = Color(0xFF2D4A2D), tonalElevation = 2.dp, shadowElevation = 2.dp) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(message, color = Color(0xFFB5E8B5), fontSize = 12.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = onDismiss) { Text("Dismiss", fontSize = 11.sp, color = Color(0xFFB5E8B5)) }
        }
    }
}

/** Inline error banner, styled to match the Gratux dark theme. */
@Composable
fun GratuxErrorBanner(message: String, onDismiss: () -> Unit) {
    Surface(color = Color(0xFF4A2D2D), tonalElevation = 2.dp, shadowElevation = 2.dp) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(message, color = Color(0xFFFFB4B4), fontSize = 12.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = onDismiss) { Text("Dismiss", fontSize = 11.sp, color = Color(0xFFFFB4B4)) }
        }
    }
}

@Composable
private fun RegistryRow(
    entry: RegistryExtension,
    record: InstalledExtension?,
    expanded: Boolean,
    onToggleDetails: () -> Unit,
    onInstall: () -> Unit,
    onUninstall: () -> Unit,
    onOpen: () -> Unit,
) {
    val updateAvailable = record != null && Versions.compare(entry.version, record.version) > 0
    Column(
        Modifier.fillMaxWidth().clickable(onClick = onToggleDetails).padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .width(34.dp)
                    .height(34.dp)
                    .background(Color(0xFF2D2D30), RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    entry.name.take(1).uppercase(),
                    color = Color(0xFF9CDCFE),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(entry.name, color = TEXT, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    if (entry.verified) {
                        Text(" ✓", color = Color(0xFF4EC9B0), fontSize = 11.sp)
                    }
                }
                Text(
                    "v${entry.version} · ${entry.publisher}" +
                        if (updateAvailable) " · update available" else "",
                    color = if (updateAvailable) Color(0xFFDCDCAA) else MUTED,
                    fontSize = 10.sp,
                )
            }
            when {
                record == null -> TextButton(onClick = onInstall) { Text("Install", fontSize = 11.sp) }
                updateAvailable -> TextButton(onClick = onInstall) { Text("Update", fontSize = 11.sp) }
                else -> TextButton(onClick = onUninstall) {
                    Text("Uninstall", fontSize = 11.sp, color = Color(0xFFF48771))
                }
            }
        }
        Text(entry.description, color = MUTED, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
        if (expanded) {
            Spacer(Modifier.height(8.dp))
            if (entry.longDescription.isNotBlank()) {
                Text(entry.longDescription, color = Color(0xFFC8C8C8), fontSize = 11.sp)
                Spacer(Modifier.height(6.dp))
            }
            Text("Categories: ${entry.categories.joinToString().ifBlank { "none" }}", color = MUTED, fontSize = 10.sp)
            Text("${entry.downloads} downloads · ${entry.releases.size} versions", color = MUTED, fontSize = 10.sp)
            Text("SDK: ${entry.sdkRange} · type: ${entry.type}", color = MUTED, fontSize = 10.sp)
            if (entry.permissions.isNotEmpty()) {
                Text("Permissions: ${entry.permissions.joinToString()}", color = MUTED, fontSize = 10.sp)
            }
            if (record != null) {
                Text(
                    "Installed ${record.version} · ${if (record.enabled) "enabled" else "disabled"} · ${record.source}",
                    color = Color(0xFF9CDCFE),
                    fontSize = 10.sp,
                )
            }
            Row {
                if (record != null) TextButton(onClick = onOpen) { Text("Reinstall", fontSize = 10.sp) }
                if (entry.repository.isNotBlank()) {
                    Text(entry.repository, color = Color(0xFF4EC9B0), fontSize = 10.sp)
                }
            }
        }
    }
}

@Composable
private fun InstalledRow(
    record: InstalledExtension,
    manifest: ExtensionManifest?,
    onToggle: (Boolean) -> Unit,
    onRevoke: (String) -> Unit,
    onUninstall: () -> Unit,
    suppressNotifications: Boolean = false,
    onSuppressNotifyChanged: (Boolean) -> Unit = {},
    serverIds: List<String> = emptyList(),
    serverReady: Boolean = false,
    serverMessage: String? = null,
    onSetupServer: () -> Unit = {},
) {
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(
                Modifier.weight(1f).clickable { expanded = !expanded },
            ) {
                Text(manifest?.name ?: record.id, color = TEXT, fontSize = 13.sp)
                Text(
                    "v${record.version} · ${manifest?.publisher ?: ""}" +
                        if (!record.verified) " · unverified" else "",
                    color = if (record.verified) MUTED else Color(0xFFDCDCAA),
                    fontSize = 10.sp,
                )
            }
            Switch(checked = record.enabled, onCheckedChange = onToggle)
            IconButton(onClick = onUninstall) {
                Icon(Icons.Filled.Delete, contentDescription = "Uninstall", tint = Color(0xFFF48771))
            }
        }
        if (serverIds.isNotEmpty()) {
            val working = serverMessage != null && serverMessage.startsWith("Setting up")
            val label = when {
                serverMessage != null -> serverMessage
                serverReady -> "Language server ready"
                else -> "Language server not installed"
            }
            val color = when {
                working -> Color(0xFF9CDCFE)
                serverMessage != null -> Color(0xFFF48771)
                serverReady -> Color(0xFF4EC9B0)
                else -> Color(0xFFDCDCAA)
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                Text(label, color = color, fontSize = 10.sp, modifier = Modifier.weight(1f))
                if (working) {
                    CircularProgressIndicator(modifier = Modifier.width(14.dp).height(14.dp), strokeWidth = 2.dp)
                } else if (!serverReady) {
                    TextButton(onClick = onSetupServer) {
                        Text(if (serverMessage != null) "Retry" else "Install server", fontSize = 10.sp)
                    }
                }
            }
        }
        if (expanded) {
            if (manifest != null) {
                if (manifest.description.isNotBlank()) {
                    Text(manifest.description, color = MUTED, fontSize = 11.sp)
                }
                Text(
                    "SDK range ${manifest.engines["gratux"] ?: "not declared"} · type ${manifest.type.name.lowercase()}",
                    color = MUTED,
                    fontSize = 10.sp,
                )
            }
            Text("Granted permissions", color = TEXT, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
            if (record.grantedPermissions.isEmpty()) {
                Text("None", color = MUTED, fontSize = 10.sp)
            }
            record.grantedPermissions.sorted().forEach { permission ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "• ${Permissions.label(permission)}",
                        color = if (Permissions.dangerOf(permission)) Color(0xFFDCDCAA) else TEXT,
                        fontSize = 10.sp,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { onRevoke(permission) }) {
                        Text("Revoke", fontSize = 10.sp, color = Color(0xFFF48771))
                    }
                }
            }
            val notGranted = manifest?.permissions.orEmpty().filterNot { it in record.grantedPermissions }
            if (notGranted.isNotEmpty()) {
                Text(
                    "Requested on first use",
                    color = MUTED,
                    fontSize = 10.sp,
                    modifier = Modifier.padding(top = 4.dp),
                )
                notGranted.sorted().forEach { permission ->
                    Text(
                        "• ${Permissions.label(permission)}",
                        color = Color(0xFFDCDCAA),
                        fontSize = 10.sp,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Suppress notifications", color = MUTED, fontSize = 10.sp, modifier = Modifier.weight(1f))
            Switch(
                checked = suppressNotifications,
                onCheckedChange = { onSuppressNotifyChanged(it) }
            )
        }
        }
    }
}

/** Ids of the language servers an extension manifest declares (contributes.languageServers). */
private fun serverIdsOf(raw: org.json.JSONObject): List<String> {
    val arr = raw.optJSONObject("contributes")?.optJSONArray("languageServers") ?: return emptyList()
    return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("id")?.takeIf { id -> id.isNotBlank() } }
}
