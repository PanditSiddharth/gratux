package com.gratux.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratux.editor.LanguageExtensions
import com.gratux.linux.ExtensionManager
import com.gratux.linux.TermuxEnv
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ExtensionManagerScreen(
    env: TermuxEnv,
    manager: ExtensionManager,
    languageExtensions: LanguageExtensions,
    onSetupServer: (String) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var extensions by remember { mutableStateOf(manager.list()) }
    var expandedId by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }

    fun reload() { extensions = manager.list() }

    val installLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { manager.install(context, uri) } }
            notice = result.fold(
                onSuccess = { "Installed: $it" },
                onFailure = { "Install failed: ${it.message}" },
            )
            reload()
        }
    }

    Column(Modifier.fillMaxSize().background(Color(0xFF1E1E1E))) {
        Surface(color = Color(0xFF3C3C3C)) {
            Row(
                Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                }
                Text("Extensions", color = Color.White, fontSize = 15.sp)
                Spacer(Modifier.weight(1f))
                Text("${extensions.count { it.enabled }} enabled", color = Color(0xFFBBBBBB), fontSize = 12.sp)
                IconButton(onClick = { installLauncher.launch(null) }) {
                    Icon(Icons.Filled.Add, contentDescription = "Install from folder", tint = Color(0xFF9CDCFE))
                }
            }
        }

        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(extensions, key = { it.id }) { ext ->
                val expanded = expandedId == ext.id
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clickable { expandedId = if (expanded) null else ext.id }
                        .padding(12.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(ext.name, color = Color(0xFFD4D4D4), fontSize = 14.sp)
                        Spacer(Modifier.width(8.dp))
                        Text("v${ext.version}", color = Color(0xFF858585), fontSize = 11.sp)
                        Spacer(Modifier.weight(1f))
                        Switch(
                            checked = ext.enabled,
                            onCheckedChange = { checked ->
                                manager.setEnabled(ext.id, checked)
                                reload()
                                if (checked && ext.languageServerId != null &&
                                    !languageExtensions.isInstalled(ext.languageServerId)
                                ) {
                                    onSetupServer(ext.languageServerId)
                                }
                            },
                            modifier = Modifier.height(24.dp),
                        )
                        IconButton(onClick = {
                            manager.delete(ext.id)
                            reload()
                        }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Filled.Delete, contentDescription = "Uninstall", tint = Color(0xFFF48771), modifier = Modifier.size(16.dp))
                        }
                    }
                    if (ext.description.isNotBlank()) {
                        Text(ext.description, color = Color(0xFF9CDCFE), fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
                    }
                    if (ext.languageServerId != null) {
                        val serverId = ext.languageServerId
                        val installed = languageExtensions.isInstalled(serverId)
                        val configured = languageExtensions.isConfigured(serverId)
                        Row(
                            Modifier.fillMaxWidth().padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                when {
                                    configured -> "Language server: ready"
                                    installed -> "Language server: installed"
                                    else -> "Language server: not installed"
                                },
                                color = when {
                                    configured -> Color(0xFF4CAF50)
                                    installed -> Color(0xFF9CDCFE)
                                    else -> Color(0xFF858585)
                                },
                                fontSize = 11.sp,
                            )
                            Spacer(Modifier.weight(1f))
                            Button(
                                onClick = { onSetupServer(serverId) },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E639C)),
                            ) {
                                Text(if (installed) "Reconfigure" else "Setup", fontSize = 11.sp)
                            }
                        }
                    }
                    Text(
                        "Commands: ${ext.commands.size}   Snippets: ${ext.snippets.size}   Themes: ${ext.themes.size}   Keys: ${ext.keybindings.size}",
                        color = Color(0xFF6A6A6A),
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    if (expanded) {
                        Spacer(Modifier.height(6.dp))
                        ext.commands.forEach { c ->
                            Text("• ${c.title}  →  ${c.action}", color = Color(0xFFC586C0), fontSize = 11.sp, modifier = Modifier.padding(start = 8.dp, top = 2.dp))
                        }
                        ext.snippets.forEach { s ->
                            Text("• ${s.prefix} [${s.language}]  →  ${s.body.take(60)}", color = Color(0xFFDCDCAA), fontSize = 11.sp, modifier = Modifier.padding(start = 8.dp, top = 2.dp))
                        }
                        ext.themes.forEach { t ->
                            Text("• theme: ${t.name}", color = Color(0xFF4EC9B0), fontSize = 11.sp, modifier = Modifier.padding(start = 8.dp, top = 2.dp))
                        }
                        ext.keybindings.forEach { k ->
                            Text("• ${k.key}  →  ${k.command}", color = Color(0xFF9CDCFE), fontSize = 11.sp, modifier = Modifier.padding(start = 8.dp, top = 2.dp))
                        }
                    }
                }
                HorizontalDivider(color = Color(0xFF2D2D2D))
            }
            if (extensions.isEmpty()) {
                item {
                    Text(
                        "No extensions installed. Use + to install a folder containing manifest.json.",
                        color = Color(0xFF6A6A6A), fontSize = 12.sp, modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }

        notice?.let {
            Text(it, color = Color(0xFF4CAF50), fontSize = 11.sp, modifier = Modifier.padding(8.dp))
        }
        Text(
            "Extensions folder: ${manager.rootPath()}",
            color = Color(0xFF6A6A6A), fontSize = 10.sp, modifier = Modifier.padding(8.dp),
        )
    }
}
