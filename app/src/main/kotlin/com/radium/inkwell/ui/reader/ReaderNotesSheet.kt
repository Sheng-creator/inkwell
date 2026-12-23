package com.radium.inkwell.ui.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.radium.inkwell.data.db.entity.NoteEntity
import com.radium.inkwell.ui.components.AppBottomSheet
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.ContentListItem
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.SquircleCorners
import com.radium.inkwell.ui.components.cardMargin
import com.radium.inkwell.ui.components.formatRelativeTime
import com.radium.inkwell.ui.components.sheetBottomInset
import com.radium.inkwell.ui.components.squircleSurface
import com.radium.inkwell.ui.theme.AppShapes
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 本书的笔记：点一条跳回选区起点（走 [ReaderViewModel.gotoChapter]，与目录跳章同一条路），
 * 「编辑」改写下的话，行尾的桶删掉它（软删，见 [NoteEntity.deletedAt]）。
 * 排版照 [ReaderBookmarksSheet]：摘录是上下文（灰），自己写的话是正文（常色）。
 */
@Composable
internal fun ReaderNotesSheet(
    notes: List<NoteEntity>,
    onDismiss: () -> Unit,
    onSelect: (NoteEntity) -> Unit,
    onEdit: (NoteEntity) -> Unit,
    onDelete: (String) -> Unit,
) {
    AppBottomSheet(onDismissRequest = onDismiss, title = "笔记", padNavigationBar = false) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = cardMargin(), vertical = Dimens.gapS),
        ) {
            if (notes.isEmpty()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = Dimens.gapXXL, bottom = Dimens.gapXXL + sheetBottomInset()),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "还没有笔记",
                        style = MiuixTheme.textStyles.body1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            } else {
                val scheme = MiuixTheme.colorScheme
                LazyColumn(
                    Modifier
                        .heightIn(max = Dimens.sheetListMaxHeight)
                        .squircleSurface(readerCardColor(), SquircleCorners.all(AppShapes.radiusLarge)),
                    contentPadding = PaddingValues(bottom = sheetBottomInset()),
                ) {
                    itemsIndexed(notes, key = { _, note -> note.id }) { index, note ->
                        if (index > 0) {
                            HorizontalDivider(Modifier.padding(horizontal = Dimens.listHorizontal))
                        }
                        ContentListItem(
                            onClick = { onSelect(note) },
                            trailingContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    AppTextButton(
                                        "编辑",
                                        onClick = { onEdit(note) },
                                        contentPadding = PaddingValues(horizontal = Dimens.gapS),
                                    )
                                    AppIconButton(onClick = { onDelete(note.id) }) {
                                        Icon(AppIcons.Delete, contentDescription = "删除笔记")
                                    }
                                }
                            },
                        ) {
                            Column {
                                Text(
                                    note.chapterTitle.ifBlank { "第 ${note.chapterIndex + 1} 章" },
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = scheme.onSurfaceVariantSummary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (note.excerpt.isNotBlank()) {
                                    Text(
                                        note.excerpt,
                                        style = MiuixTheme.textStyles.body2,
                                        color = scheme.onSurfaceVariantSummary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    note.noteText,
                                    style = MiuixTheme.textStyles.body2,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    formatRelativeTime(note.updatedAt),
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = scheme.onSurfaceVariantSummary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
