package com.munmusic.app.ui

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.munmusic.app.R
import com.munmusic.app.collection.CollectionRepository
import com.munmusic.app.library.LibraryIndex
import com.munmusic.app.library.LibraryRepository
import com.munmusic.app.library.Track
import com.munmusic.app.loudness.LoudnessRepository
import com.munmusic.app.transfer.TransferService
import com.munmusic.app.transfer.TransferState
import com.munmusic.app.ui.collection.CollectionAction
import com.munmusic.app.ui.collection.PlaylistScreen
import com.munmusic.app.ui.library.MenuAction
import com.munmusic.app.ui.library.LibraryScreen
import com.munmusic.app.ui.library.SearchScreen
import com.munmusic.app.ui.library.TrackGroup
import com.munmusic.app.ui.library.TrackListScreen
import com.munmusic.app.ui.library.folderName
import com.munmusic.app.ui.options.OptionsScreen
import com.munmusic.app.ui.transfer.TransferScreen
import kotlinx.coroutines.flow.StateFlow

private const val LIBRARY = "library"
private const val SEARCH = "search"
private const val FOLDER = "folder"
private const val PLAYLIST = "playlist"
private const val TRANSFER = "transfer"
private const val OPTIONS = "options"

/** [playingId] là bài đang phát; [onPlay] nhận danh sách đang xem và vị trí bài được chọn. */
@Composable
fun MunNavHost(
    library: LibraryRepository,
    collection: CollectionRepository,
    loudness: LoudnessRepository,
    act: CollectionAction,
    transfer: StateFlow<TransferState>,
    onTransfer: (on: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    playingId: Long? = null,
    onPlay: (tracks: List<Track>, startIndex: Int) -> Unit = { _, _ -> },
    onMore: (Track, List<MenuAction>) -> Unit = { _, _ -> },
) {
    // Khóa đổi khi bỏ bớt màn hình: ngăn xếp do bản cũ lưu còn trỏ tới màn hình đã xóa, khôi phục nó thì app văng.
    val nav = key("folders-only") { rememberNavController() }
    val index by library.index.collectAsStateWithLifecycle()
    val loaded by library.loaded.collectAsStateWithLifecycle()
    // Đọc ở đây để quay lại thư viện không phải chờ lại.
    val playlists by collection.playlists.collectAsStateWithLifecycle(null)
    val favorites by collection.favorites.collectAsStateWithLifecycle(null)
    val readFailures by collection.readFailures.collectAsStateWithLifecycle()
    // Tiến độ đổi liên tục; derivedStateOf để thư viện chỉ vẽ lại khi bật hoặc tắt.
    val transferState = transfer.collectAsStateWithLifecycle()
    val receiving by remember(transferState) { derivedStateOf { transferState.value is TransferState.Running } }
    val onTrackMore: (Track) -> Unit = { onMore(it, emptyList()) }
    // Mọi màn hình con đều mở từ thư viện. Quay thẳng về đó thì chạm nút hai lần không ra màn hình trống.
    val back: () -> Unit = { nav.popBackStack(LIBRARY, inclusive = false) }

    NavHost(nav, startDestination = LIBRARY, modifier = modifier) {
        composable(LIBRARY) {
            LibraryScreen(
                index = index,
                loaded = loaded,
                playingId = playingId,
                onPlay = onPlay,
                onMore = onTrackMore,
                onFolder = { nav.openFolder(it.path) },
                onSearch = { nav.navigate(SEARCH) { launchSingleTop = true } },
                onOptions = { nav.navigate(OPTIONS) { launchSingleTop = true } },
                onAccessGranted = library::refresh,
                playlists = playlists,
                favorites = favorites,
                readFailures = readFailures,
                onPlaylist = { nav.navigate("$PLAYLIST/$it") { launchSingleTop = true } },
                onCreatePlaylist = { name -> act { createPlaylist(name) } },
                onAddMusic = { nav.navigate(TRANSFER) { launchSingleTop = true } },
                receiving = receiving,
            )
        }
        composable(TRANSFER) {
            val state by transfer.collectAsStateWithLifecycle()
            // Tắt màn hình điện thoại hay sang app khác cũng là rời đi.
            LifecycleStartEffect(Unit) {
                TransferService.onScreen(true)
                onStopOrDispose { TransferService.onScreen(false) }
            }
            TransferScreen(state = state, onSwitch = onTransfer, onBack = back)
        }
        composable(OPTIONS) {
            val balanced by loudness.isOn.collectAsStateWithLifecycle()
            val progress by loudness.progress.collectAsStateWithLifecycle(null)
            OptionsScreen(balanced = balanced, progress = progress, onBalance = loudness::setOn, onBack = back)
        }
        composable(SEARCH) {
            SearchScreen(index = index, playingId = playingId, onPlay = onPlay, onMore = onTrackMore, onBack = back)
        }
        composable("$FOLDER?path={path}") { entry ->
            val path = entry.arguments?.getString("path").orEmpty()
            val rootName = stringResource(R.string.folder_root)
            TrackListScreen(
                group = remember(index, path) { index.folderGroup(path, rootName) },
                loaded = loaded,
                playingId = playingId,
                onPlay = onPlay,
                onMore = onTrackMore,
                onBack = back,
            )
        }
        composable("$PLAYLIST/{id}") { entry ->
            PlaylistScreen(
                id = entry.arguments?.getString("id")?.toLongOrNull() ?: -1,
                collection = collection,
                playlists = playlists,
                loaded = loaded,
                playingId = playingId,
                onPlay = onPlay,
                onMore = onMore,
                act = act,
                onBack = back,
            )
        }
    }
}

// Đường dẫn nằm sau dấu ? vì nó chứa "/" hoặc rỗng.
private fun NavHostController.openFolder(path: String) =
    navigate("$FOLDER?path=${Uri.encode(path)}") { launchSingleTop = true }

private fun LibraryIndex.folderGroup(path: String, rootName: String): TrackGroup? =
    folders.find { it.path == path }?.let { TrackGroup(folderName(it.path, rootName), it.path, it.tracks) }
