package com.gratux.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratux.linux.BootstrapInstaller
import com.gratux.linux.TermuxEnv
import kotlinx.coroutines.launch

@Composable
fun SetupScreen(env: TermuxEnv, onInstalled: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var progress by remember { mutableStateOf<BootstrapInstaller.Progress?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF1E1E1E))
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Gratux", color = Color(0xFFD4D4D4), fontSize = 34.sp, fontFamily = FontFamily.Monospace)
        Spacer(Modifier.height(8.dp))
        Text(
            "A mobile Linux development environment",
            color = Color(0xFF9CDCFE),
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(28.dp))

        Surface(
            color = Color(0xFF252526),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp),
        ) {
            Column(Modifier.padding(18.dp)) {
                Text("Linux environment", color = Color(0xFFD4D4D4), fontSize = 16.sp)
                Spacer(Modifier.height(8.dp))
                Text(
                    "Gratux installs the Termux Play Store bootstrap (bash, coreutils, " +
                        "curl, dpkg-deb, ...) inside the app and uses the Termux package " +
                        "repositories for Node.js, Python, Git, compilers and more.",
                    color = Color(0xFFBBBBBB),
                    fontSize = 13.sp,
                )
                Spacer(Modifier.height(12.dp))
                val downloadSize = when (env.arch) {
                    "arm" -> "~22 MB"
                    "aarch64", "x86_64" -> "~25 MB"
                    else -> "unsupported"
                }
                Text(
                    "Device architecture: ${env.arch}   •   download: $downloadSize",
                    color = Color(0xFF858585),
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                )
                Spacer(Modifier.height(16.dp))

                if (busy) {
                    val p = progress
                    LinearProgressIndicator(
                        progress = {
                            val total = p?.bytesTotal ?: 0L
                            if (total > 0) (p!!.bytesDone.toFloat() / total).coerceIn(0f, 1f) else 0f
                        },
                        modifier = Modifier.fillMaxWidth(),
                        color = Color(0xFF4CAF50),
                        trackColor = Color(0xFF3C3C3C),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        p?.let {
                            if (it.bytesTotal > 0) {
                                "${it.phase}  ${formatBytes(it.bytesDone)} / ${formatBytes(it.bytesTotal)}"
                            } else if (it.filesDone > 0) {
                                "${it.phase}  (${it.filesDone} files)"
                            } else {
                                it.phase
                            }
                        } ?: "Starting...",
                        color = Color(0xFFBBBBBB),
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                } else {
                    Button(
                        onClick = {
                            busy = true
                            error = null
                            scope.launch {
                                try {
                                    BootstrapInstaller(context, env).install { progress = it }
                                    onInstalled()
                                } catch (t: Throwable) {
                                    error = t.message ?: t.toString()
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E639C)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Install Linux environment", color = Color.White)
                    }
                }

                error?.let {
                    Spacer(Modifier.height(12.dp))
                    Text(it, color = Color(0xFFF48771), fontSize = 12.sp)
                }
            }
        }

        Spacer(Modifier.height(18.dp))
        Text(
            "Gratux is licensed under GPL-3.0-only and uses Termux libraries and " +
                "packages under their respective licenses. See the included open-source notices.",
            color = Color(0xFF6A6A6A),
            fontSize = 11.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 520.dp),
        )
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format("%.1f MB", bytes / 1024.0 / 1024.0)
    bytes >= 1024L -> String.format("%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}
