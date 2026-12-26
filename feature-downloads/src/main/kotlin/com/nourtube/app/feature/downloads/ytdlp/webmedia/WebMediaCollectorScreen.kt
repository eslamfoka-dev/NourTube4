package com.nourtube.app.feature.downloads.ytdlp.webmedia

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * شاشة اختيار ميديا الصفحة: مربعات اختيار + اختيار الكل + تنزيل المحدد
 * بترتيب ظهوره في الصفحة. الصور المصغرة متسابة لطبقة العرض الحالية
 * في المشروع (ما افترضتش مكتبة صور بعينها) — مكانها [thumbnail].
 * — Muse رقم 6
 */
@Composable
fun WebMediaCollectorScreen(
    items: List<WebMediaItem>,
    onDownloadSelected: (List<WebMediaItem>) -> Unit,
    modifier: Modifier = Modifier,
    thumbnail: @Composable (WebMediaItem) -> Unit = {},
) {
    val selection = remember(items) { WebMediaSelection(items) }
    var version by remember(items) { mutableStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") version // إعادة تركيب عند تغيّر الاختيار

    Column(modifier.fillMaxSize().padding(16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("ميديا الصفحة (${selection.selectedCount}/${selection.totalCount})",
                Modifier.weight(1f))
            TextButton(onClick = {
                if (selection.allSelected) selection.clear() else selection.selectAll()
                version++
            }) { Text(if (selection.allSelected) "إلغاء الكل" else "اختيار الكل") }
        }

        if (items.isEmpty()) {
            Text("ما لقيناش صور أو فيديوهات في الصفحة دي.")
        }

        LazyColumn(Modifier.weight(1f)) {
            items(items, key = { it.id }) { item ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = selection.isSelected(item),
                        onCheckedChange = { selection.toggle(item); version++ },
                    )
                    thumbnail(item)
                    Column(Modifier.weight(1f).padding(start = 8.dp)) {
                        Text(item.displayName, maxLines = 2)
                        Text(
                            when (item.kind) {
                                WebMediaKind.IMAGE -> "صورة"
                                WebMediaKind.VIDEO -> "فيديو"
                                WebMediaKind.AUDIO -> "صوت"
                            } + (item.width?.let { w -> item.height?.let { h -> " • $w×$h" } } ?: ""),
                        )
                    }
                }
            }
        }

        Button(
            onClick = { onDownloadSelected(selection.selectedInPageOrder()) },
            enabled = selection.selectedCount > 0,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("تنزيل المحدد (${selection.selectedCount})") }
    }
}
