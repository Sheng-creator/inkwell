package com.radium.inkwell.ui.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.style.TextOverflow
import com.radium.inkwell.ui.components.AppAlertDialog
import com.radium.inkwell.ui.components.CompactTextArea
import com.radium.inkwell.ui.components.Dimens
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 写笔记 / 改笔记共用的输入弹窗（[AppAlertDialog]，同选字替换那套）：上面是锚住的那句原文
 * （只读，认位置用），下面是多行输入框。
 *
 * 新建时从选区进来、[initialText] 为空；编辑时从笔记面板进来、预填已存的话。
 * 空着不让保存（[confirmEnabled]）：笔记的正文就是笔记本身，空的一条只会留个没有内容的锚。
 * 确认走 [AppAlertDialog] 的 closeOnConfirm：先收弹窗和键盘，动画播完才落库、才清选区。
 */
@Composable
internal fun ReaderNoteDialog(
    excerpt: String,
    initialText: String,
    title: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf(initialText) }
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = title,
        confirmText = "保存",
        onConfirm = { onConfirm(text.trim()) },
        confirmEnabled = text.isNotBlank(),
        closeOnConfirm = true,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Dimens.gapS)) {
            if (excerpt.isNotBlank()) {
                Text(
                    excerpt,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            CompactTextArea(
                value = text,
                onValueChange = { text = it },
                placeholder = "写下你的想法",
            )
        }
    }
}
