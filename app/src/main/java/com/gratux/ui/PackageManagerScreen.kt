package com.gratux.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratux.linux.PackageInfo
import com.gratux.linux.PackageManager
import com.gratux.linux.Shell
import com.gratux.linux.TermuxEnv
import kotlinx.coroutines.launch

@Composable
fun PackageManagerScreen(env: TermuxEnv, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val shell = remember { Shell(env) }
    val pm = remember { PackageManager(env, shell) }

    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<PackageInfo>>(emptyList()) }
    var installed by remember { mutableStateOf(pm.installed()) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Search the Termux repositories, or update the index first.") }
    var showLog by remember { mutableStateOf(false) }

    val log = remember { StringBuilder() }
    var logText by remember { mutableStateOf("") }

    fun append(line: String) {
        log.append(line).append('\n')
        if (log.length > 30_000) log.delete(0, log.length - 20_000)
        logText = log.toString()
    }

    fun search() {
        if (busy || query.isBlank()) return
        scope.launch {
            busy = true
            status = "Searching \"$query\"..."
            val found = pm.search(query.trim(), ::append)
            results = found
            status = "${found.size} package(s) found"
            busy = false
        }
    }

    fun install(name: String) {
        if (busy) return
        scope.launch {
            busy = true
            status = "Installing $name..."
            val code = pm.install(name, ::append)
            installed = pm.installed()
            status = if (code == 0) "Installed $name" else "Installation of $name failed (exit $code)"
            busy = false
        }
    }

    fun remove(name: String) {
        if (busy) return
        scope.launch {
            busy = true
            status = "Removing $name..."
            val code = pm.remove(name, ::append)
            installed = pm.installed()
            status = if (code == 0) "Removed $name" else "Removal of $name failed (exit $code)"
            busy = false
        }
    }

    fun updateIndex() {
        if (busy) return
        scope.launch {
            busy = true
            status = "Updating package index..."
            val code = pm.update(::append)
            status = if (code == 0) "Package index updated" else "Index update failed (exit $code)"
            busy = false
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
                Text("Packages", color = Color.White, fontSize = 15.sp)
                Spacer(Modifier.weight(1f))
                Text(
                    "${installed.size} installed",
                    color = Color(0xFFBBBBBB),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(end = 4.dp),
                )
                IconButton(onClick = { updateIndex() }, enabled = !busy) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Update index", tint = Color.White)
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = { Text("Search packages (nodejs, python, git...)", fontSize = 13.sp) },
                textStyle = TextStyle(color = Color(0xFFD4D4D4), fontSize = 13.sp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { search() }),
                leadingIcon = {
                    Icon(Icons.Filled.Search, contentDescription = null, tint = Color(0xFF858585))
                },
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = { search() },
                enabled = !busy && query.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E639C)),
            ) { Text("Search") }
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = Color(0xFF4CAF50),
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(status, color = Color(0xFF9CDCFE), fontSize = 12.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { showLog = !showLog }) {
                Text(if (showLog) "Hide log" else "Show log", fontSize = 12.sp)
            }
        }

        if (showLog) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(160.dp)
                    .padding(horizontal = 8.dp)
                    .background(Color(0xFF111111)),
            ) {
                val scroll = rememberScrollState()
                LaunchedEffect(logText) { scroll.scrollTo(scroll.maxValue) }
                Text(
                    logText.ifEmpty { "(no output yet)" },
                    color = Color(0xFFD4D4D4),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    modifier = Modifier.fillMaxSize().verticalScroll(scroll).padding(6.dp),
                )
            }
        }

        HorizontalDivider(color = Color(0xFF3C3C3C))

        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(results, key = { it.name }) { pkg ->
                val isInstalled = pkg.name in installed
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(pkg.name, color = Color(0xFFD4D4D4), fontSize = 14.sp, fontFamily = FontFamily.Monospace)
                        Text(pkg.version, color = Color(0xFF858585), fontSize = 11.sp)
                    }
                    if (isInstalled) {
                        OutlinedButton(onClick = { remove(pkg.name) }, enabled = !busy) {
                            Text("Remove", fontSize = 12.sp, color = Color(0xFFF48771))
                        }
                    } else {
                        Button(
                            onClick = { install(pkg.name) },
                            enabled = !busy,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E639C)),
                        ) { Text("Install", fontSize = 12.sp) }
                    }
                }
                HorizontalDivider(color = Color(0xFF2D2D2D))
            }
            if (results.isEmpty() && !busy) {
                item {
                    Text(
                        "No results. Install the environment and press Search.",
                        color = Color(0xFF6A6A6A),
                        fontSize = 12.sp,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }
    }
}
