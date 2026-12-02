package com.gratux.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
fun CommandPalette(
    commands: List<Pair<String, () -> Unit>>,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    val filtered = remember(query, commands) {
        if (query.isBlank()) commands else commands.filter { it.first.contains(query, ignoreCase = true) }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            color = Color(0xFF252526),
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(0.94f).heightIn(min = 180.dp, max = 420.dp),
        ) {
            Column(Modifier.padding(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                    singleLine = true,
                    placeholder = { Text("Type a command...") },
                    textStyle = TextStyle(color = Color(0xFFD4D4D4), fontSize = 14.sp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { onDismiss() }),
                )
                Spacer(Modifier.height(6.dp))
                LazyColumn(Modifier.weight(1f)) {
                    items(filtered) { (title, action) ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { action(); onDismiss() }
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(title, color = Color(0xFFD4D4D4), fontSize = 13.sp)
                        }
                    }
                    if (filtered.isEmpty()) {
                        item { Text("No matching commands", color = Color(0xFF6A6A6A), fontSize = 12.sp, modifier = Modifier.padding(8.dp)) }
                    }
                }
            }
        }
    }
}
