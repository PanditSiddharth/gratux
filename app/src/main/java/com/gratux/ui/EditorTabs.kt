package com.gratux.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** VS Code style tab strip for the open files. The active tab shows "●" while it has unsaved changes. */
@Composable
fun EditorTabBar(
    tabs: List<java.io.File>,
    active: java.io.File?,
    activeDirty: Boolean,
    onSelect: (java.io.File) -> Unit,
    onClose: (java.io.File) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .height(32.dp)
            .background(Color(0xFF252526))
            .horizontalScroll(rememberScrollState()),
    ) {
        tabs.forEach { file ->
            val isActive = file.absolutePath == active?.absolutePath
            Row(
                Modifier
                    .fillMaxHeight()
                    .background(if (isActive) Color(0xFF1E1E1E) else Color(0xFF2D2D2D))
                    .clickable { onSelect(file) }
                    .padding(start = 10.dp, end = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    file.name,
                    color = if (isActive) Color.White else Color(0xFF9D9D9D),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 140.dp),
                )
                Box(
                    Modifier.size(26.dp).clickable { onClose(file) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (isActive && activeDirty) "●" else "×",
                        color = Color(0xFFBBBBBB),
                        fontSize = if (isActive && activeDirty) 10.sp else 15.sp,
                    )
                }
            }
            Box(Modifier.width(1.dp).fillMaxHeight().background(Color(0xFF3C3C3C)))
        }
    }
}
