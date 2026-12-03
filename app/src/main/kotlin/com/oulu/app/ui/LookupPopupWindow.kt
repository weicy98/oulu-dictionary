package com.oulu.app.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberWindowState
import com.oulu.app.LookupPopup
import com.oulu.core.eudic.WordList
import dev.nucleusframework.application.DecoratedWindow

/**
 * Borderless card shown next to the cursor after a selection.
 *
 * A separate window rather than an in-window `Popup`: the main window is
 * usually behind whichever application the text came from, so an in-window
 * popup would be invisible.
 */
@Composable
fun LookupPopupWindow(
    popup: LookupPopup,
    lists: List<WordList>,
    selectedListName: String,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
    onPickList: (WordList) -> Unit,
    translation: com.oulu.app.TranslationState,
    showTranslation: Boolean,
    onTranslate: () -> Unit,
) {
    // Screen coordinates are physical pixels; WindowPosition.Absolute takes dp.
    val density = androidx.compose.ui.platform.LocalDensity.current
    val anchor = remember(popup.position, density) {
        val p = popup.position
        if (p == null) {
            WindowPosition(Alignment.Center)
        } else {
            with(density) {
                WindowPosition.Absolute((p.x + 12).toDp(), (p.y + 20).toDp())
            }
        }
    }
    // The window height follows the measured content rather than a guess based
    // on character count: CJK and Latin glyphs differ enough that an estimate
    // clipped the action row for one and left a gap for the other.
    com.oulu.core.util.Log.info(
        "Popup",
        "positioning: screen=${popup.position} anchorSpec=${anchor::class.simpleName} " +
            "density=${density.density}",
    )
    val windowState = rememberWindowState(position = anchor, size = DpSize(CARD_WIDTH, 120.dp))

    var listMenuOpen by remember { mutableStateOf(false) }

    DecoratedWindow(
        onCloseRequest = onDismiss,
        state = windowState,
        visible = true,
        title = "取词",
        undecorated = true,
        transparent = true,
        alwaysOnTop = true,
        resizable = false,
        // Deliberately unfocused: taking focus would clear the selection in the
        // application the text came from, which is the opposite of what a
        // "keep reading and collect words" tool should do.
        //
        // This does not make the buttons unresponsive — click handling is
        // governed by `clickThrough`, which stays false (the default).
        // Dismissal on an outside click therefore cannot come from focus loss
        // and is handled by the global mouse hook instead.
        focusable = false,
    ) {
        // Publish the real on-screen bounds so the global hook can tell a press
        // on this card from a press anywhere else. The window has no native
        // frame, so its top-left is exactly `anchor`.
        var cardSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
        LaunchedEffect(cardSize, anchor, density) {
            if (cardSize == androidx.compose.ui.unit.IntSize.Zero) return@LaunchedEffect
            with(density) {
                // Grow the window to the card's measured height so nothing is
                // clipped and no transparent band is left below the content.
                val needed = cardSize.height.toDp()
                if (windowState.size.height != needed) {
                    windowState.size = DpSize(CARD_WIDTH, needed)
                }
                popup.boundsOnScreen = java.awt.Rectangle(
                    anchor.x.toPx().toInt(),
                    anchor.y.toPx().toInt(),
                    cardSize.width.coerceAtLeast(1),
                    cardSize.height.coerceAtLeast(1),
                )
            }
        }

        // A separate 1px inset keeps the rounded card from clipping.
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight(unbounded = true)
                .onSizeChanged { cardSize = it }
                .padding(6.dp)
                .border(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant,
                    shape = RoundedCornerShape(10.dp),
                ),
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                Text(
                    popup.term,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = (MAX_LINES * 19).dp)
                        .verticalScroll(rememberScrollState()),
                )
                if (showTranslation) {
                    Spacer(Modifier.height(6.dp))
                    when (translation) {
                        // Idle still shows the button, so the action is always
                        // available and behaves the same whether or not the
                        // "look up automatically" option is on.
                        is com.oulu.app.TranslationState.Idle -> {
                            TextButton(
                                onClick = onTranslate,
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                    horizontal = 0.dp,
                                    vertical = 0.dp,
                                ),
                            ) {
                                Text(
                                    "查询释义",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }

                        is com.oulu.app.TranslationState.Loading -> Row(
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            androidx.compose.material3.CircularProgressIndicator(
                                modifier = Modifier.size(12.dp),
                                strokeWidth = 1.5.dp,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "正在查询…",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        is com.oulu.app.TranslationState.Done -> Column {
                            translation.translation.phonetic?.let {
                                Text(
                                    it,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            translation.translation.definitions.forEach { def ->
                                Text(
                                    def,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            Text(
                                translation.translation.provider.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        is com.oulu.app.TranslationState.Error -> Text(
                            translation.message,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }

                Spacer(Modifier.height(6.dp))

                // The target list is a real control: it shows where the word
                // will land and lets the user change it before saving.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "加入",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(4.dp))
                    androidx.compose.foundation.layout.Box {
                        TextButton(
                            onClick = { listMenuOpen = true },
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                horizontal = 6.dp,
                                vertical = 0.dp,
                            ),
                        ) {
                            Text(
                                "$selectedListName ▾",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        DropdownMenu(
                            expanded = listMenuOpen,
                            onDismissRequest = { listMenuOpen = false },
                        ) {
                            val scroll = rememberScrollState()
                            Column(Modifier.height(220.dp).verticalScroll(scroll)) {
                                lists.forEach { list ->
                                    DropdownMenuItem(
                                        text = { Text(list.name, style = MaterialTheme.typography.labelMedium) },
                                        onClick = {
                                            listMenuOpen = false
                                            onPickList(list)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    TextButton(
                        onClick = onDismiss,
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text("取消", style = MaterialTheme.typography.labelMedium)
                    }
                    TextButton(
                        onClick = onSave,
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text("加入生词本", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

private val CARD_WIDTH = 300.dp

/** Longest the selection may grow before the text area starts scrolling. */
private const val MAX_LINES = 4
