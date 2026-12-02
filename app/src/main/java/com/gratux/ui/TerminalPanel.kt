package com.gratux.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratux.terminal.TerminalSession

/** Grabbable divider between the editor and the terminal. */
@Composable
fun TerminalResizeHandle(
    onDragStart: () -> Unit = {},
    onResize: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    Box(
        modifier
            .fillMaxWidth()
            .height(28.dp)
            .background(Color(0xFF4A4A4A))
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { onDragStart() },
                ) { _, amount ->
                    onResize(-with(density) { amount.toDp().value })
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .width(72.dp)
                .height(5.dp)
                .background(Color(0xFFD0D0D0), RoundedCornerShape(3.dp)),
        )
    }
}

@Composable
fun TerminalPanel(
    session: TerminalSession,
    tabs: List<TerminalSession>,
    activeIndex: Int,
    onSelectTab: (Int) -> Unit,
    onNewTab: () -> Unit,
    onCloseTab: (Int) -> Unit,
    onDragStart: () -> Unit = {},
    onResize: (Float) -> Unit,
    maximized: Boolean = false,
    onToggleMaximize: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val output by session.output.collectAsState()
    val running by session.isRunning.collectAsState()
    var input by remember { mutableStateOf("") }
    val scroll = rememberScrollState()
    val density = LocalDensity.current

    LaunchedEffect(session) { input = "" }
    LaunchedEffect(output) { scroll.scrollTo(scroll.maxValue) }

    fun send() {
        if (input.isEmpty()) session.write("\n") else session.execute(input)
        input = ""
    }

    Column(modifier = modifier.background(Color(0xFF1E1E1E))) {
        // Header doubles as a resize handle: dragging it up/down resizes the panel.
        Row(
            Modifier
                .fillMaxWidth()
                .height(40.dp)
                .background(Color(0xFF252526))
                .pointerInput(Unit) {
                    detectVerticalDragGestures(
                        onDragStart = { onDragStart() },
                    ) { _, amount ->
                        onResize(-with(density) { amount.toDp().value })
                    }
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(Modifier.weight(1f).fillMaxHeight().horizontalScroll(rememberScrollState())) {
                tabs.forEachIndexed { index, _ ->
                    val active = index == activeIndex
                    Box(
                        Modifier
                            .background(if (active) Color(0xFF1E1E1E) else Color(0xFF2D2D2D))
                            .padding(start = 2.dp, top = 3.dp, end = 2.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                onClick = { onSelectTab(index) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                modifier = Modifier.height(26.dp),
                            ) {
                                Text(
                                    "Terminal ${index + 1}",
                                    fontSize = 10.sp,
                                    color = if (active) Color(0xFFFFFFFF) else Color(0xFF9D9D9D),
                                )
                            }
                            if (tabs.size > 1) {
                                IconButton(
                                    onClick = { onCloseTab(index) },
                                    modifier = Modifier.size(20.dp),
                                ) {
                                    Icon(
                                        Icons.Filled.Close,
                                        contentDescription = "Close terminal ${index + 1}",
                                        tint = Color(0xFF9D9D9D),
                                        modifier = Modifier.size(12.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            // Always-visible labelled button so creating another shell is obvious.
            TextButton(
                onClick = onNewTab,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                modifier = Modifier.height(28.dp),
            ) {
                Text("+ New", fontSize = 10.sp, color = Color(0xFF4CAF50))
            }
            Text(
                if (running) "●" else "○",
                color = if (running) Color(0xFF4CAF50) else Color(0xFF858585),
                fontSize = 10.sp,
            )
            IconButton(onClick = { session.clear() }, modifier = Modifier.size(26.dp)) {
                Icon(
                    Icons.Filled.DeleteSweep,
                    contentDescription = "Clear",
                    tint = Color(0xFFBBBBBB),
                    modifier = Modifier.size(14.dp),
                )
            }
            IconButton(onClick = { session.restart() }, modifier = Modifier.size(26.dp)) {
                Icon(
                    Icons.Filled.Refresh,
                    contentDescription = "Restart",
                    tint = Color(0xFFBBBBBB),
                    modifier = Modifier.size(14.dp),
                )
            }
            TextButton(
                onClick = onToggleMaximize,
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                modifier = Modifier.height(30.dp),
            ) {
                Text(
                    if (maximized) "↓ Back" else "↑ Full",
                    fontSize = 10.sp,
                    color = Color(0xFF4CAF50),
                )
            }
        }

        Box(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            Text(
                AnsiText.parse(output.ifEmpty { "Starting shell...\n" }),
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                lineHeight = 16.sp,
            )
        }

        // Extra keys row (Termux-style)
        Row(
            Modifier
                .fillMaxWidth()
                .background(Color(0xFF1A1A1A))
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val keys = listOf(
                "Esc" to "\u001B", "Tab" to "\t",
                "Ctrl+C" to "\u0003", "Ctrl+D" to "\u0004", "Ctrl+Z" to "\u001A",
                "Ctrl+L" to "\u000C", "Ctrl+A" to "\u0001", "Ctrl+E" to "\u0005",
                "Ctrl+U" to "\u0015", "Ctrl+K" to "\u000B", "Ctrl+W" to "\u0017",
                "↑" to "\u001B[A", "↓" to "\u001B[B", "←" to "\u001B[D", "→" to "\u001B[C",
                "Home" to "\u001B[H", "End" to "\u001B[F",
            )
            for ((label, seq) in keys) {
                TextButton(
                    onClick = { session.write(seq) },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    modifier = Modifier.height(26.dp),
                ) {
                    Text(label, fontSize = 11.sp, color = Color(0xFFBBBBBB), fontFamily = FontFamily.Monospace)
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().background(Color(0xFF252526)).padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("\$", color = Color(0xFF4CAF50), fontFamily = FontFamily.Monospace, fontSize = 13.sp)
            Spacer(Modifier.width(6.dp))
            BasicTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f),
                textStyle = TextStyle(color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
            )
            IconButton(onClick = { send() }, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Filled.Send, contentDescription = "Send", tint = Color(0xFF4CAF50), modifier = Modifier.size(18.dp))
            }
        }
    }
}
