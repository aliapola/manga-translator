package com.mangatranslator.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.mangatranslator.app.web.HistoryEntry

/** سابقه‌ی صفحه‌های خوانده‌شده (جدیدترین اول) با درصد پیشرفت؛ لمس = باز کردن و ادامه از همان‌جا. */
@Composable
fun HistoryDialog(
    history: List<HistoryEntry>,
    onOpen: (String) -> Unit,
    onDelete: (String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit
) {
    val sorted = remember(history) { history.sortedByDescending { it.time } }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = MaterialTheme.shapes.large,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth().fillMaxHeight(0.8f)
        ) {
            Column {
                Text(
                    "سابقه",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 8.dp)
                )
                Divider()
                if (sorted.isEmpty()) {
                    Box(Modifier.fillMaxWidth().weight(1f).padding(24.dp), contentAlignment = Alignment.Center) {
                        Text("سابقه خالی است.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                        items(sorted, key = { it.url }) { e ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpen(e.url) }
                                    .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        e.title.ifBlank { e.url },
                                        fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        e.url + "  •  " + (e.scroll * 100).toInt() + "٪",
                                        fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(onClick = { onDelete(e.url) }, modifier = Modifier.size(36.dp)) {
                                    Icon(Icons.Filled.Close, contentDescription = "حذف", modifier = Modifier.size(16.dp))
                                }
                            }
                            Divider()
                        }
                    }
                    TextButton(onClick = onClear, modifier = Modifier.align(Alignment.End)) {
                        Text("پاک‌کردن سابقه")
                    }
                }
            }
        }
    }
}
