package com.munmusic.app.ui.collection

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.munmusic.app.R
import com.munmusic.app.collection.PlaylistInfo
import com.munmusic.app.library.LibraryIndex
import com.munmusic.app.ui.MunSheet
import com.munmusic.app.ui.library.Once
import kotlinx.coroutines.launch

/** Chọn playlist để thêm một bài, hoặc tạo playlist mới cho bài đó. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToPlaylistSheet(
    playlists: List<PlaylistInfo>,
    onPick: (PlaylistInfo) -> Unit,
    onCreate: (name: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var naming by rememberSaveable { mutableStateOf(false) }
    if (naming) {
        // Back hoặc Cancel trong hộp đặt tên thì quay về danh sách playlist.
        var created by remember { mutableStateOf(false) }
        NameDialog(
            title = stringResource(R.string.new_playlist),
            confirm = stringResource(R.string.create),
            onConfirm = {
                created = true
                onCreate(it)
            },
            onDismiss = { if (created) onDismiss() else naming = false },
        )
        return
    }

    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val once = remember { Once() }
    MunSheet(onDismiss, sheet) {
        Text(
            text = stringResource(R.string.add_to_playlist),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                .semantics { heading() },
        )
        HorizontalDivider()
        LazyColumn {
            item(key = "new") { NewPlaylistRow { naming = true } }
            items(playlists, key = { it.id }) { playlist ->
                PlaylistRow(playlist) {
                    once {
                        onPick(playlist)
                        scope.launch { sheet.hide() }.invokeOnCompletion { onDismiss() }
                    }
                }
            }
        }
    }
}

/**
 * Bài còn đang chờ được thêm vào playlist. Thư viện đã quét xong mà không có nó thì bỏ, để tấm chọn playlist không
 * bỗng mở ra về sau khi file quay lại.
 */
internal fun pendingAdd(id: Long?, index: LibraryIndex, loaded: Boolean): Long? =
    id?.takeIf { !loaded || index.track(it) != null }
