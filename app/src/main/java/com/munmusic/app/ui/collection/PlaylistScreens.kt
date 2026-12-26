package com.munmusic.app.ui.collection

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.munmusic.app.R
import com.munmusic.app.collection.CollectionRepository
import com.munmusic.app.collection.PlaylistEntry
import com.munmusic.app.collection.PlaylistInfo
import com.munmusic.app.collection.Read
import com.munmusic.app.library.Track
import com.munmusic.app.ui.BackButton
import com.munmusic.app.ui.EmptyState
import com.munmusic.app.ui.LoadingState
import com.munmusic.app.ui.MediaRow
import com.munmusic.app.ui.library.MenuAction
import com.munmusic.app.ui.library.Once
import com.munmusic.app.ui.library.TrackRow
import com.munmusic.app.ui.library.trackCount
import com.munmusic.app.ui.theme.MunColors
import com.munmusic.app.ui.topBarInsets
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Chạy một thay đổi trên playlist, yêu thích. Database lỗi thì người gọi không phải lo: app hiện thông báo ngắn. */
typealias CollectionAction = (suspend CollectionRepository.() -> Unit) -> Unit

/**
 * Chạy [block] và trả về false thay vì ném lỗi. Màn hình đóng giữa chừng (xoay máy) thì việc ghi đã bắt đầu vẫn
 * làm cho xong.
 */
internal suspend fun CollectionRepository.tryChange(block: suspend CollectionRepository.() -> Unit): Boolean =
    try {
        withContext(NonCancellable) { block() }
        true
    } catch (e: Exception) {
        Log.w("Collection", "Could not change playlists or favorites", e)
        false
    }

/** Nội dung tab Playlists. [playlists] là null khi chưa đọc xong; [failed] là đọc không được. */
@Composable
fun PlaylistsTab(
    playlists: List<PlaylistInfo>?,
    padding: PaddingValues,
    onOpen: (id: Long) -> Unit,
    onCreate: (name: String) -> Unit,
    failed: Boolean = false,
) {
    var naming by rememberSaveable { mutableStateOf(false) }
    when {
        failed -> EmptyState(stringResource(R.string.read_failed), Modifier.padding(padding))
        playlists == null -> LoadingState()
        playlists.isEmpty() -> EmptyState(
            modifier = Modifier.padding(padding),
            title = stringResource(R.string.playlists_empty),
            detail = stringResource(R.string.playlists_empty_detail),
            action = { Button(onClick = { naming = true }) { Text(stringResource(R.string.new_playlist)) } },
        )
        else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
            item(key = "new", contentType = "new") { NewPlaylistRow { naming = true } }
            items(playlists, key = { it.id }, contentType = { "playlist" }) { playlist ->
                PlaylistRow(playlist) { onOpen(playlist.id) }
            }
        }
    }
    if (naming) {
        NameDialog(
            title = stringResource(R.string.new_playlist),
            confirm = stringResource(R.string.create),
            onConfirm = onCreate,
            onDismiss = { naming = false },
        )
    }
}

@Composable
internal fun NewPlaylistRow(onClick: () -> Unit) {
    MediaRow(
        title = stringResource(R.string.new_playlist),
        subtitle = null,
        onClick = onClick,
        leading = { RowIcon(R.drawable.ic_add) },
    )
}

@Composable
internal fun PlaylistRow(playlist: PlaylistInfo, onClick: () -> Unit) {
    MediaRow(
        title = playlist.name,
        subtitle = trackCount(playlist.count),
        onClick = onClick,
        leading = { RowIcon(R.drawable.ic_queue) },
    )
}

@Composable
private fun RowIcon(icon: Int) {
    Icon(
        painter = painterResource(icon),
        contentDescription = null,
        tint = MunColors.TextSecondary,
        modifier = Modifier.size(52.dp).padding(14.dp),
    )
}

/** Một playlist đang mở: chạm để phát, kéo tay cầm để đổi chỗ, menu của bài có thêm xóa và đưa lên xuống. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistScreen(
    id: Long,
    collection: CollectionRepository,
    playlists: List<PlaylistInfo>?,
    loaded: Boolean,
    playingId: Long?,
    onPlay: (tracks: List<Track>, startIndex: Int) -> Unit,
    onMore: (Track, List<MenuAction>) -> Unit,
    act: CollectionAction,
    onBack: () -> Unit,
) {
    val entries by remember(id) { collection.entriesOf(id) }.collectAsStateWithLifecycle(null)
    val info = playlists?.find { it.id == id }
    val failures by collection.readFailures.collectAsStateWithLifecycle()
    val failed = Read.Playlists in failures || Read.Entries in failures
    var renaming by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { BackButton(onBack) },
                actions = {
                    if (info != null) PlaylistMenu(onRename = { renaming = true }, onDelete = { deleting = true })
                },
                windowInsets = topBarInsets(),
            )
        },
    ) { insets ->
        val rows = entries
        // Khai báo ngoài nhánh if: vị trí đang xem còn giữ được khi xoay máy.
        val list = rememberLazyListState()
        when {
            !loaded || playlists == null || rows == null -> LoadingState(Modifier.padding(insets))
            failed -> EmptyState(stringResource(R.string.read_failed), Modifier.padding(insets))
            info == null -> EmptyState(stringResource(R.string.playlist_gone), Modifier.padding(insets))
            else -> {
                val current by rememberUpdatedState(rows)
                val reorder = remember(list) { DragReorder(list, headerCount = 1) { current } }
                LaunchedEffect(rows) { reorder.dropIfGone() }
                reorder.AutoScroll()
                val move: (Int, Int) -> Unit = { from, to ->
                    act {
                        try {
                            move(id, from, to)
                        } catch (e: Exception) {
                            reorder.discard()
                            throw e
                        }
                    }
                }
                val shown = reorder.order
                LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = insets) {
                    item(key = "header", contentType = "header") { PlaylistHeader(info, rows.isEmpty()) }
                    items(shown.size, key = { shown[it].rowId }, contentType = { "track" }) { i ->
                        val entry = shown[i]
                        val dragged = reorder.draggedKey == entry.rowId
                        val steps = stepsFor(i, shown.size).map { step ->
                            MenuAction(step.label) { act { moveEntry(id, entry.rowId, step.by) } }
                        }
                        val remove = MenuAction(R.string.remove_from_playlist) { act { removeEntry(id, entry.rowId) } }
                        val spoken = steps.map { step -> stringResource(step.label) to step.run }
                        Box(
                            // Hàng đang kéo đi theo ngón tay và nằm trên; các hàng khác trượt vào chỗ mới.
                            if (dragged) {
                                Modifier.zIndex(1f)
                                    .graphicsLayer { translationY = reorder.offset }
                                    .background(MunColors.Raised)
                            } else {
                                Modifier.animateItem()
                            },
                        ) {
                            TrackRow(
                                track = entry.track,
                                isPlaying = entry.track.id == playingId,
                                onClick = { onPlay(shown.map { it.track }, i) },
                                onMore = { onMore(entry.track, listOf(remove) + steps) },
                                modifier = Modifier.semantics {
                                    customActions = spoken.map { (label, run) ->
                                        CustomAccessibilityAction(label) { run(); true }
                                    }
                                },
                                beforeMore = {
                                    DragHandle(reorder, entry) { from, to -> move(from, to) }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (renaming && info != null) {
        NameDialog(
            title = stringResource(R.string.rename_playlist),
            confirm = stringResource(R.string.save),
            initial = info.name,
            onConfirm = { name -> act { rename(id, name) } },
            onDismiss = { renaming = false },
        )
    }
    if (deleting && info != null) {
        DeleteDialog(
            name = info.name,
            onConfirm = {
                onBack()
                act { delete(id) }
            },
            onDismiss = { deleting = false },
        )
    }
}

@Composable
private fun PlaylistHeader(playlist: PlaylistInfo, empty: Boolean) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
        Text(
            text = playlist.name,
            style = MaterialTheme.typography.headlineSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = trackCount(playlist.count),
            style = MaterialTheme.typography.bodyMedium,
            color = MunColors.TextSecondary,
        )
        if (empty) {
            Text(
                text = stringResource(R.string.playlist_empty),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 32.dp),
            )
            Text(
                text = stringResource(R.string.playlist_empty_detail),
                style = MaterialTheme.typography.bodyMedium,
                color = MunColors.TextSecondary,
            )
        }
    }
}

/** Kéo để đổi chỗ. Không đọc cho trình đọc màn hình: hàng đã có hành động "Move up", "Move down". */
@Composable
private fun DragHandle(reorder: DragReorder, entry: PlaylistEntry, onDrop: (from: Int, to: Int) -> Unit) {
    val drop by rememberUpdatedState(onDrop)
    Box(
        Modifier
            .size(48.dp)
            // Chạm không kéo thì bỏ qua, không để hàng bên dưới hiểu là chọn bài.
            .pointerInput(Unit) { detectTapGestures {} }
            .pointerInput(reorder, entry.rowId) {
                detectVerticalDragGestures(
                    onDragStart = { reorder.start(entry.rowId) },
                    onDragEnd = { reorder.end()?.let { (from, to) -> drop(from, to) } },
                    onDragCancel = { reorder.cancel() },
                ) { change, amount ->
                    change.consume()
                    reorder.drag(amount)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(R.drawable.ic_drag), contentDescription = null, tint = MunColors.TextSecondary)
    }
}

@Composable
private fun PlaylistMenu(onRename: () -> Unit, onDelete: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(painterResource(R.drawable.ic_more), stringResource(R.string.playlist_options))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.rename)) },
                onClick = {
                    open = false
                    onRename()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.delete_playlist)) },
                onClick = {
                    open = false
                    onDelete()
                },
            )
        }
    }
}

/** Hỏi tên playlist. Tên toàn khoảng trắng thì không bấm được nút đồng ý. */
@Composable
internal fun NameDialog(
    title: String,
    confirm: String,
    onConfirm: (name: String) -> Unit,
    onDismiss: () -> Unit,
    initial: String = "",
) {
    // Chọn sẵn cả tên cũ: gõ là thay luôn.
    var name by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length)))
    }
    val once = remember { Once() }
    val valid = name.text.isNotBlank()
    val submit = {
        if (valid) {
            once {
                onConfirm(name.text)
                onDismiss()
            }
        }
    }
    val focus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.playlist_name)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
                LaunchedEffect(Unit) { focus.requestFocus() }
            }
        },
        confirmButton = { TextButton(onClick = submit, enabled = valid) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun DeleteDialog(name: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val once = remember { Once() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(R.string.delete_playlist_title, name), maxLines = 3, overflow = TextOverflow.Ellipsis)
        },
        text = {
            Text(stringResource(R.string.delete_playlist_detail), Modifier.verticalScroll(rememberScrollState()))
        },
        confirmButton = {
            TextButton(
                onClick = {
                    once {
                        onDismiss()
                        onConfirm()
                    }
                },
            ) { Text(stringResource(R.string.delete)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
