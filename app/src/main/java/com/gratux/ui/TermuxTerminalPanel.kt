package com.gratux.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color as AndroidColor
import android.graphics.Typeface
import android.view.inputmethod.InputMethodManager
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.gratux.terminal.TermuxTerminalSession
import com.termux.terminal.TerminalColors
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import java.io.File
import java.util.Properties

private const val ESC = "\u001b"
private const val MIN_FONT_SP = 8
private const val MAX_FONT_SP = 32
private const val DEFAULT_FONT_SP = 14

private val HeaderBg = Color(0xFF252526)
private val Green = Color(0xFF4CAF50)

/** What was last applied to the single TerminalView (avoid redoing work on every recomposition). */
private class AppliedState(var textPx: Int = 0, var signature: Long = Long.MIN_VALUE)

@Composable
fun TermuxTerminalPanel(
    sessions: List<TermuxTerminalSession>,
    activeIndex: Int,
    onSelect: (Int) -> Unit,
    onAdd: () -> Unit,
    onClose: (Int) -> Unit,
    onResize: (Float) -> Unit = {},
    onDragStart: () -> Unit = {},
    maximized: Boolean = false,
    onToggleMaximize: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val session = sessions.getOrElse(activeIndex) { sessions.first() }
    val density = LocalDensity.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val error by session.error.collectAsState()
    val generation by session.generation.collectAsState()
    val terminalViewRef = remember { arrayOfNulls<TerminalView>(1) }
    val applied = remember { AppliedState() }
    val homeDir = remember { File(context.filesDir, "home") }

    // Font size is shared by all tabs and remembered between launches.
    val prefs = remember { context.getSharedPreferences("gratux_terminal", Context.MODE_PRIVATE) }
    val fontSp = remember {
        mutableIntStateOf(prefs.getInt("font_sp", DEFAULT_FONT_SP).coerceIn(MIN_FONT_SP, MAX_FONT_SP))
    }
    val changeFont = remember {
        { delta: Int ->
            val next = (fontSp.intValue + delta).coerceIn(MIN_FONT_SP, MAX_FONT_SP)
            if (next != fontSp.intValue) {
                fontSp.intValue = next
                prefs.edit().putInt("font_sp", next).apply()
            }
        }
    }

    // Sticky modifier keys driven by the extra-keys row.
    val ctrlActive = remember { mutableStateOf(false) }
    val altActive = remember { mutableStateOf(false) }
    val shiftActive = remember { mutableStateOf(false) }

    // Connect the visible session to this view: repaint requests and clipboard access.
    DisposableEffect(session) {
        session.screenListener = { terminalViewRef[0]?.onScreenUpdated() }
        session.host = object : TermuxTerminalSession.Host {
            override fun copyToClipboard(text: String) {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("terminal", text))
            }

            override fun pasteFromClipboard(): String? {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                return cm?.primaryClip?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)?.coerceToText(context)?.toString()
            }
        }
        onDispose {
            session.screenListener = null
            session.host = null
        }
    }

    val client = remember(context) {
        object : TerminalViewClient {
            // Pinch to zoom: every ~10% change moves the font one step.
            override fun onScale(scale: Float): Float {
                if (scale < 0.9f) { changeFont(-1); return 1f }
                if (scale > 1.1f) { changeFont(1); return 1f }
                return scale
            }
            override fun onSingleTapUp(e: MotionEvent) {
                val view = terminalViewRef[0] ?: return
                view.requestFocus()
                view.post {
                    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
                }
            }
            // Back must keep navigating the app, not get swallowed as an ESC key press.
            override fun shouldBackButtonBeMappedToEscape(): Boolean = false
            override fun shouldEnforceCharBasedInput(): Boolean = false
            override fun shouldUseCtrlSpaceWorkaround(): Boolean = false
            override fun isTerminalViewSelected(): Boolean = true
            override fun copyModeChanged(copyMode: Boolean) {}
            override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession): Boolean = false
            override fun onKeyUp(keyCode: Int, e: KeyEvent): Boolean = false
            override fun onLongPress(event: MotionEvent): Boolean = false
            override fun readControlKey(): Boolean = ctrlActive.value
            override fun readAltKey(): Boolean = altActive.value
            override fun readShiftKey(): Boolean = shiftActive.value
            override fun readFnKey(): Boolean = false
            override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession): Boolean {
                // Ctrl/Alt from the extra-keys row apply to a single key press.
                if (ctrlActive.value) ctrlActive.value = false
                if (altActive.value) altActive.value = false
                return false
            }
            override fun onEmulatorSet() { terminalViewRef[0]?.onScreenUpdated() }
            override fun logError(tag: String, message: String) {}
            override fun logWarn(tag: String, message: String) {}
            override fun logInfo(tag: String, message: String) {}
            override fun logDebug(tag: String, message: String) {}
            override fun logVerbose(tag: String, message: String) {}
            override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {}
            override fun logStackTrace(tag: String, e: Exception) {}
        }
    }

    Column(modifier = modifier.background(Color(0xFF1E1E1E))) {
        // One thin row for everything: drag grip, tabs and tools. Dragging anywhere on the
        // row (that is not a button) resizes the terminal.
        Row(
            Modifier
                .fillMaxWidth()
                .height(30.dp)
                .background(HeaderBg)
                .pointerInput(density) {
                    detectVerticalDragGestures(
                        onDragStart = { onDragStart() },
                        onVerticalDrag = { change, dragAmount ->
                            change.consume()
                            onResize(-with(density) { dragAmount.toDp().value })
                        },
                    )
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .padding(horizontal = 8.dp)
                    .size(width = 14.dp, height = 3.dp)
                    .background(Color(0xFF6B6B6B), RoundedCornerShape(2.dp)),
            )
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                sessions.forEachIndexed { index, tab ->
                    TabChip(
                        label = "${index + 1}",
                        session = tab,
                        active = index == activeIndex,
                        canClose = sessions.size > 1,
                        onClick = { onSelect(index) },
                        onClose = { onClose(index) },
                    )
                }
            }
            HeaderButton(onClick = onAdd) {
                Icon(Icons.Filled.Add, "New terminal", tint = Green, modifier = Modifier.size(17.dp))
            }
            HeaderButton(onClick = { changeFont(-1) }, width = 24.dp) {
                Text("A−", color = Color(0xFFBBBBBB), fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
            HeaderButton(onClick = { changeFont(1) }, width = 24.dp) {
                Text("A+", color = Color(0xFFBBBBBB), fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
            HeaderButton(onClick = { session.clear() }) {
                Icon(Icons.Filled.DeleteSweep, "Clear", tint = Color(0xFFBBBBBB), modifier = Modifier.size(15.dp))
            }
            HeaderButton(onClick = { session.restart() }) {
                Icon(Icons.Filled.Refresh, "Restart", tint = Color(0xFFBBBBBB), modifier = Modifier.size(15.dp))
            }
            HeaderButton(onClick = onToggleMaximize, width = 26.dp) {
                Text(if (maximized) "↓" else "↑", color = Green, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp),
                factory = { ctx ->
                    TerminalView(ctx, null).apply {
                        terminalViewRef[0] = this
                        // TerminalView does not create its renderer in the constructor.
                        // Initialize it before the first layout pass, otherwise onSizeChanged()
                        // calls updateSize() with a null mRenderer and crashes the app.
                        // NOTE: setTextSize() takes PIXELS, not dp/sp.
                        val px = textSizePx(density, fontSp.intValue)
                        applied.textPx = px
                        setTextSize(px)
                        setBackgroundColor(AndroidColor.BLACK)
                        setTerminalViewClient(client)
                        isFocusable = true
                        isFocusableInTouchMode = true
                        setOnFocusChangeListener { _, hasFocus -> if (hasFocus) onScreenUpdated() }
                    }
                },
                update = { view ->
                    // Reading generation here makes this block re-run when the shell is
                    // (re)started after the view was created.
                    @Suppress("UNUSED_VARIABLE")
                    val observedGeneration = generation
                    view.setTerminalViewClient(client)

                    // Font size (A-/A+, pinch).
                    val px = textSizePx(density, fontSp.intValue)
                    if (px != applied.textPx) {
                        applied.textPx = px
                        view.setTextSize(px)
                    }

                    // Show the active tab's session.
                    val terminalSession = session.underlyingSession
                    var attached = false
                    if (terminalSession != null && view.currentSession !== terminalSession) {
                        view.attachSession(terminalSession)
                        attached = true
                        view.post {
                            view.requestFocus()
                            view.onScreenUpdated()
                        }
                    }

                    // Termux-style customization: ~/.termux/colors.properties and font.ttf.
                    val signature = customizationSignature(homeDir)
                    if (attached || signature != applied.signature) {
                        applied.signature = signature
                        applyCustomization(view, terminalSession ?: view.currentSession, homeDir)
                    }
                },
            )

            val message = error
            if (message != null) {
                Row(
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .background(Color(0xE6401010))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        message,
                        color = Color(0xFFFFB4AB),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { session.restart() },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text("Retry", fontSize = 11.sp, color = Green)
                    }
                }
            }
        }

        ExtraKeysRow(
            ctrlActive = ctrlActive.value,
            altActive = altActive.value,
            shiftActive = shiftActive.value,
            onToggleCtrl = { ctrlActive.value = !ctrlActive.value },
            onToggleAlt = { altActive.value = !altActive.value },
            onToggleShift = { shiftActive.value = !shiftActive.value },
            onSend = {
                if (!IdeShortcuts.dispatchEditorExtraKey(it, ctrlActive.value, altActive.value, shiftActive.value)) {
                    session.write(it)
                }
            },
        )
    }
}

private fun textSizePx(density: androidx.compose.ui.unit.Density, sp: Int): Int =
    with(density) { sp.sp.toPx() }.toInt().coerceAtLeast(12)

private fun customizationSignature(home: File): Long {
    val dir = File(home, ".termux")
    return File(dir, "colors.properties").lastModified() * 31 + File(dir, "font.ttf").lastModified()
}

/** Applies ~/.termux/colors.properties and ~/.termux/font.ttf like Termux does. */
private fun applyCustomization(view: TerminalView, termSession: TerminalSession?, home: File) {
    val dir = File(home, ".termux")
    var background = AndroidColor.BLACK
    runCatching {
        val props = Properties()
        val colors = File(dir, "colors.properties")
        if (colors.isFile) colors.inputStream().use { props.load(it) }
        TerminalColors.COLOR_SCHEME.updateWith(props)
        termSession?.emulator?.mColors?.reset()
        props.getProperty("background")?.trim()?.let { background = AndroidColor.parseColor(it) }
    }
    view.setBackgroundColor(background)
    runCatching {
        val font = File(dir, "font.ttf")
        view.setTypeface(if (font.isFile) Typeface.createFromFile(font) else Typeface.MONOSPACE)
    }
    view.onScreenUpdated()
}

@Composable
private fun TabChip(
    label: String,
    session: TermuxTerminalSession,
    active: Boolean,
    canClose: Boolean,
    onClick: () -> Unit,
    onClose: () -> Unit,
) {
    val running by session.isRunning.collectAsState()
    Row(
        Modifier
            .height(22.dp)
            .background(if (active) Color(0xFF3C3C3C) else Color.Transparent, RoundedCornerShape(4.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("●", color = if (running) Green else Color(0xFF858585), fontSize = 7.sp)
        Spacer(Modifier.width(4.dp))
        Text(
            label,
            color = if (active) Color.White else Color(0xFFAAAAAA),
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
        )
        if (active && canClose) {
            Text(
                "×",
                color = Color(0xFFBBBBBB),
                fontSize = 14.sp,
                modifier = Modifier
                    .padding(start = 4.dp)
                    .clickable(onClick = onClose)
                    .padding(horizontal = 3.dp),
            )
        }
    }
}

@Composable
private fun HeaderButton(onClick: () -> Unit, width: Dp = 28.dp, content: @Composable () -> Unit) {
    Box(
        Modifier.width(width).fillMaxHeight().clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** Keys that phone keyboards lack but terminals need. */
@Composable
private fun ExtraKeysRow(
    ctrlActive: Boolean,
    altActive: Boolean,
    shiftActive: Boolean,
    onToggleCtrl: () -> Unit,
    onToggleAlt: () -> Unit,
    onToggleShift: () -> Unit,
    onSend: (String) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(34.dp)
            .background(HeaderBg)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 4.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ExtraKey("ESC") { onSend(ESC) }
        ExtraKey("TAB") { onSend("\t") }
        ExtraKey("CTRL", active = ctrlActive) { onToggleCtrl() }
        ExtraKey("ALT", active = altActive) { onToggleAlt() }
        ExtraKey("←") { onSend("$ESC[D") }
        ExtraKey("↓") { onSend("$ESC[B") }
        ExtraKey("↑") { onSend("$ESC[A") }
        ExtraKey("→") { onSend("$ESC[C") }
        ExtraKey("SHIFT", active = shiftActive) { onToggleShift() }
        ExtraKey("HOME") { onSend("$ESC[H") }
        ExtraKey("END") { onSend("$ESC[F") }
        ExtraKey("PGUP") { onSend("$ESC[5~") }
        ExtraKey("PGDN") { onSend("$ESC[6~") }
        ExtraKey("-") { onSend("-") }
        ExtraKey("/") { onSend("/") }
        ExtraKey("|") { onSend("|") }
        ExtraKey("~") { onSend("~") }
        ExtraKey("^C") { onSend("\u0003") }
        ExtraKey("^D") { onSend("\u0004") }
    }
}

@Composable
private fun ExtraKey(label: String, active: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = 36.dp)
            .fillMaxHeight()
            .background(
                if (active) Color(0xFF007ACC) else Color(0xFF3C3C3C),
                RoundedCornerShape(4.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
    }
}
