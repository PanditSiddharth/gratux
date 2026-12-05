package com.gratux.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratux.editor.LanguageExtensions
import com.gratux.editor.LspManager
import com.gratux.editor.LanguageServerSpec
import com.gratux.extensions.ExtensionRuntime
import com.gratux.extensions.Permissions
import com.gratux.linux.TermuxEnv
import kotlinx.coroutines.launch

@Composable
fun LanguageServersScreen(
    env: TermuxEnv,
    manager: LspManager,
    languageExtensions: LanguageExtensions,
    runtime: ExtensionRuntime,
    initialInstall: String? = null,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var statuses by remember { mutableStateOf(manager.statuses()) }
    var installing by remember { mutableStateOf<String?>(null) }
    var log by remember { mutableStateOf("") }

    fun reload() { statuses = manager.statuses() }

    fun runSetup(serverId: String) {
        installing = serverId
        log = ""
        scope.launch {
            try {
                val owner = manager.ownerOfServer(serverId)
                if (owner != null && !runtime.hasExtensionPermission(owner, Permissions.LSP_REGISTER)) {
                    if (!runtime.requestExtensionPermission(owner, Permissions.LSP_REGISTER)) {
                        log = "Permission was not granted; ${manager.spec(serverId)?.label ?: serverId} was not started.\n"
                        return@launch
                    }
                    val spec = manager.spec(serverId)
                    if (spec != null && manager.isInstalled(spec)) {
                        log = "Permission granted. ${spec.label} is ready for matching files.\n"
                        reload()
                        return@launch
                    }
                }
                languageExtensions.setup(serverId) { line -> log += line }
                log += "[done]\n"
                reload()
            } catch (error: Exception) {
                log += "Setup failed: ${error.message}\n"
            } finally {
                installing = null
            }
        }
    }

    LaunchedEffect(initialInstall) {
        if (!initialInstall.isNullOrBlank()) runSetup(initialInstall)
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
                Text("Language servers", color = Color.White, fontSize = 15.sp)
                Spacer(Modifier.weight(1f))
                Text("${statuses.count { it.installed }} installed", color = Color(0xFFBBBBBB), fontSize = 12.sp)
            }
        }

        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(statuses, key = { it.spec.id }) { status ->
                val owner = manager.ownerOfServer(status.spec.id)
                val authorized = owner == null || runtime.hasExtensionPermission(owner, Permissions.LSP_REGISTER)
                ServerRow(
                    spec = status.spec,
                    installed = status.installed,
                    running = status.running,
                    authorized = authorized,
                    busy = installing == status.spec.id,
                    onInstall = { runSetup(status.spec.id) },
                )
                HorizontalDivider(color = Color(0xFF2D2D2D))
            }
        }

        if (log.isNotEmpty()) {
            val scroll = rememberScrollState()
            LaunchedEffect(log) { scroll.scrollTo(scroll.maxValue) }
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(140.dp)
                    .background(Color(0xFF111111))
                    .padding(8.dp),
            ) {
                Text(
                    log,
                    color = Color(0xFFD4D4D4),
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.fillMaxSize().verticalScroll(scroll),
                )
            }
        }

        Text(
            "Language extensions are small integrations. Server binaries are separate downloads; install them with each row's Install button. Only installed servers run for matching files.",
            color = Color(0xFF6A6A6A), fontSize = 10.sp, modifier = Modifier.padding(8.dp),
        )
    }
}

@Composable
private fun ServerRow(
    spec: LanguageServerSpec,
    installed: Boolean,
    running: Boolean,
    authorized: Boolean,
    busy: Boolean,
    onInstall: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(spec.label, color = Color(0xFFD4D4D4), fontSize = 14.sp)
            Spacer(Modifier.weight(1f))
            val status = when {
                running -> "running"
                !authorized -> "permission needed"
                installed -> "installed"
                else -> "not installed"
            }
            val color = when {
                running -> Color(0xFF4CAF50)
                !authorized -> Color(0xFFDCDCAA)
                installed -> Color(0xFF9CDCFE)
                else -> Color(0xFF858585)
            }
            Text(status, color = color, fontSize = 11.sp)
            if (!installed || !authorized) {
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = onInstall,
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E639C)),
                ) {
                    Text(
                        when {
                            busy -> "Working…"
                            !authorized -> "Enable"
                            else -> "Install"
                        },
                        fontSize = 11.sp,
                    )
                }
            }
        }
        Text(
            spec.languages.sorted().joinToString(", "),
            color = Color(0xFFC586C0), fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp),
        )
        Text(spec.description, color = Color(0xFF6A6A6A), fontSize = 10.sp, modifier = Modifier.padding(top = 2.dp))
    }
}
