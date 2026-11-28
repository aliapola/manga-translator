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
import com.mangatranslator.app.web.Bookmark
import com.mangatranslator.app.web.HistoryEntry
import com.mangatranslator.app.web.ReadingData

/** کتابخانه: ادامه خواندن (آخرین چپتر هر سریال)، نشانک‌ها و تاریخچه. */
@Composable
fun LibraryDialog(
    history: List<HistoryEntry>,
    bookmarks: List<Bookmark>,
    onOpen: (String) -> Unit,
    onDeleteHistory: (String) -> Unit,
    onDeleteBookmark: (String) -> Unit,
    onClearHistory: () -> Unit,
    onDismiss: () -> Unit
) {
    var tab by remember { mutableIntStateOf(0) }
    val titles = listOf("ادامه خواندن", "نشانک‌ها", "تاریخچه")

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = MaterialTheme.shapes.large,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth().fillMaxHeight(0.82f)
        ) {
            Column {
                TabRow(selectedTabIndex = tab) {
                    titles.forEachIndexed { i, t ->
                        Tab(selected = tab == i, onClick = { tab = i },
                            text = { Text(t, fontSize = 13.sp, maxLines = 1) })
                    }
                }

                val cont = remember(history) { ReadingData.continueReading(history) }
                val sortedHistory = remember(history) { history.sortedByDescending { it.time } }

                when (tab) {
                    0 -> ItemList(
                        modifier = Modifier.weight(1f),
                        empty = "هنوز چپتری نخوانده‌اید.",
                        rows = cont.map {
                            Row3(it.url, ReadingData.seriesName(it.series),
                                (it.title.ifBlank { it.url }) + "  •  " + (it.scroll * 100).toInt() + "٪", null)
                        },
                        onOpen = onOpen, onDelete = null
                    )
                    1 -> ItemList(
                        modifier = Modifier.weight(1f),
                        empty = "نشانکی ندارید. از منوی سه‌نقطه «افزودن نشانک» را بزنید.",
                        rows = bookmarks.map { Row3(it.url, it.title.ifBlank { it.url }, it.url, null) },
                        onOpen = onOpen, onDelete = onDeleteBookmark
                    )
                    else -> Column(Modifier.weight(1f)) {
                        Box(Modifier.weight(1f)) {
                            ItemList(
                                modifier = Modifier.fillMaxSize(),
                                empty = "تاریخچه خالی است.",
                                rows = sortedHistory.map { Row3(it.url, it.title.ifBlank { it.url }, it.url, null) },
                                onOpen = onOpen, onDelete = onDeleteHistory
                            )
                        }
                        if (sortedHistory.isNotEmpty()) {
                            TextButton(onClick = onClearHistory, modifier = Modifier.align(Alignment.End)) {
                                Text("پاک‌کردن تاریخچه")
                            }
                        }
                    }
                }
            }
        }
    }
}

private class Row3(val url: String, val title: String, val subtitle: String, val extra: String?)

@Composable
private fun ItemList(
    modifier: Modifier,
    empty: String,
    rows: List<Row3>,
    onOpen: (String) -> Unit,
    onDelete: ((String) -> Unit)?
) {
    if (rows.isEmpty()) {
        Box(modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(empty, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    LazyColumn(modifier.fillMaxWidth()) {
        items(rows, key = { it.url }) { r ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clickable { onOpen(r.url) }.padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    Text(r.title, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(r.subtitle, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (onDelete != null) {
                    IconButton(onClick = { onDelete(r.url) }, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = "حذف", modifier = Modifier.size(16.dp))
                    }
                }
            }
            Divider()
        }
    }
}
