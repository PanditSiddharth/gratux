package com.gratux.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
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
import com.gratux.linux.Shell
import com.gratux.linux.TermuxEnv
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun GitPanel(env: TermuxEnv, workingDir: File, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val shell = remember { Shell(env) }
    var output by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var commitMsg by remember { mutableStateOf("") }
    var cloneUrl by remember { mutableStateOf("") }
    var showClone by remember { mutableStateOf(false) }

    fun append(line: String) { output += line + "\n" }

    fun run(cmd: String) {
        if (busy) return
        scope.launch {
            busy = true
            output = ""
            append("$ $cmd")
            val code = shell.run(cmd, cwd = workingDir) { append(it) }
            append("[exit $code]")
            busy = false
        }
    }

    Column(Modifier.fillMaxSize().background(Color(0xFF1E1E1E))) {
        Surface(color = Color(0xFF3C3C3C)) {
            Row(Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.Filled.ArrowBack, contentDescription = "Back", tint = Color.White) }
                Text("Source Control (Git)", color = Color.White, fontSize = 15.sp)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { run("git status") }, enabled = !busy) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Status", tint = Color.White)
                }
            }
        }

        Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(onClick = { run("git status") }, enabled = !busy, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E639C))) { Text("Status", fontSize = 12.sp) }
            Button(onClick = { run("git log --oneline -20") }, enabled = !busy, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E639C))) { Text("Log", fontSize = 12.sp) }
            Button(onClick = { run("git diff") }, enabled = !busy, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E639C))) { Text("Diff", fontSize = 12.sp) }
            Button(onClick = { run("git add -A && git status") }, enabled = !busy, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E639C))) { Text("Stage All", fontSize = 12.sp) }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(onClick = { run("git commit -m ${Shell.quote(commitMsg.ifBlank { "update" })}") }, enabled = !busy, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF388A34))) { Text("Commit", fontSize = 12.sp) }
            Button(onClick = { run("git push") }, enabled = !busy, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E639C))) { Text("Push", fontSize = 12.sp) }
            Button(onClick = { run("git pull") }, enabled = !busy, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E639C))) { Text("Pull", fontSize = 12.sp) }
            Button(onClick = { showClone = true }, enabled = !busy, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E639C))) { Text("Clone", fontSize = 12.sp) }
            Button(onClick = { run("git init") }, enabled = !busy, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E639C))) { Text("Init", fontSize = 12.sp) }
        }

        OutlinedTextField(
            value = commitMsg,
            onValueChange = { commitMsg = it },
            modifier = Modifier.fillMaxWidth().padding(8.dp),
            placeholder = { Text("Commit message") },
            singleLine = true,
            textStyle = TextStyle(color = Color(0xFFD4D4D4), fontSize = 13.sp),
        )

        Box(Modifier.weight(1f).fillMaxWidth().padding(8.dp).background(Color(0xFF111111))) {
            val scroll = rememberScrollState()
            LaunchedEffect(output) { scroll.scrollTo(scroll.maxValue) }
            Text(
                output.ifEmpty { "Run a git command to see output here." },
                color = Color(0xFFD4D4D4),
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                modifier = Modifier.fillMaxSize().verticalScroll(scroll).padding(6.dp),
            )
        }

        if (busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = Color(0xFF4CAF50), trackColor = Color(0xFF3C3C3C))
        }
    }

    if (showClone) {
        AlertDialog(
            onDismissRequest = { showClone = false },
            title = { Text("Clone repository") },
            text = {
                OutlinedTextField(
                    value = cloneUrl,
                    onValueChange = { cloneUrl = it },
                    label = { Text("Repository URL") },
                    singleLine = true,
                    textStyle = TextStyle(color = Color(0xFFD4D4D4), fontSize = 12.sp),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (cloneUrl.isNotBlank()) {
                        run("git clone ${Shell.quote(cloneUrl)}")
                        showClone = false
                    }
                }) { Text("Clone") }
            },
            dismissButton = { TextButton(onClick = { showClone = false }) { Text("Cancel") } },
        )
    }
}
