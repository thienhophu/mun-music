package com.munmusic.app.ui.library

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.munmusic.app.R
import com.munmusic.app.library.Track
import com.munmusic.app.ui.MunSheet
import com.munmusic.app.ui.SecondaryText
import kotlinx.coroutines.launch

/** Mục riêng của một màn hình, thêm vào cuối menu bài. */
data class MenuAction(@StringRes val label: Int, val run: () -> Unit)

/** Menu của một bài, mở từ nút ba chấm trong danh sách. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackMenu(
    track: Track,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onDismiss: () -> Unit,
    extras: List<MenuAction> = emptyList(),
) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val tap = remember(track) { Once() }
    val choose: (() -> Unit) -> Unit = { action ->
        tap {
            action()
            scope.launch { sheet.hide() }.invokeOnCompletion { onDismiss() }
        }
    }

    MunSheet(onDismiss, sheet) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 16.dp)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                SecondaryText(track.artist)
            }
            HorizontalDivider()
            MenuItem(R.string.play_next) { choose(onPlayNext) }
            MenuItem(R.string.add_to_queue) { choose(onAddToQueue) }
            MenuItem(R.string.add_to_playlist) { choose(onAddToPlaylist) }
            extras.forEach { MenuItem(it.label) { choose(it.run) } }
        }
    }
}

/** Chỉ cho lần chạm đầu đi qua: tấm trượt còn nhận chạm trong lúc đang đóng. */
internal class Once {
    private var done = false

    operator fun invoke(action: () -> Unit) {
        if (done) return
        done = true
        action()
    }
}

@Composable
private fun MenuItem(@StringRes label: Int, onClick: () -> Unit) {
    Text(
        text = stringResource(label),
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .wrapContentHeight()
            .padding(horizontal = 24.dp, vertical = 8.dp),
    )
}
