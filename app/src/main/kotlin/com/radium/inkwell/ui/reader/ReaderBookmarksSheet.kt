package com.radium.inkwell.ui.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.radium.inkwell.data.db.entity.SyncBookmarkEntity
import com.radium.inkwell.ui.components.AppBottomSheet
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppIcons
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
 * 本书的书签：点一条跳回那个位置（走 [ReaderViewModel.gotoChapter]，与目录跳章同一条路），
 * 行尾的桶删掉它（软删，见 [SyncBookmarkEntity.deletedAt]）。
 */
@Composable
internal fun ReaderBookmarksSheet(
    bookmarks: List<SyncBookmarkEntity>,
    onDismiss: () -> Unit,
    onSelect: (SyncBookmarkEntity) -> Unit,
    onDelete: (String) -> Unit,
) {
    AppBottomSheet(onDismissRequest = onDismiss, title = "书签", padNavigationBar = false) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = cardMargin(), vertical = Dimens.gapS),
        ) {
            if (bookmarks.isEmpty()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = Dimens.gapXXL, bottom = Dimens.gapXXL + sheetBottomInset()),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "还没有书签",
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
                    itemsIndexed(bookmarks, key = { _, bookmark -> bookmark.id }) { index, bookmark ->
                        if (index > 0) {
                            HorizontalDivider(Modifier.padding(horizontal = Dimens.listHorizontal))
                        }
                        ContentListItem(
                            onClick = { onSelect(bookmark) },
                            trailingContent = {
                                AppIconButton(onClick = { onDelete(bookmark.id) }) {
                                    Icon(AppIcons.Delete, contentDescription = "删除书签")
                                }
                            },
                        ) {
                            Column {
                                Text(
                                    bookmark.chapterTitle.ifBlank { "第 ${bookmark.chapterIndex + 1} 章" },
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = scheme.onSurfaceVariantSummary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (bookmark.excerpt.isNotBlank()) {
                                    Text(
                                        bookmark.excerpt,
                                        style = MiuixTheme.textStyles.body2,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    formatRelativeTime(bookmark.createdAt),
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
