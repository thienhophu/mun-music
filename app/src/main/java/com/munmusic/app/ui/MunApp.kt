package com.munmusic.app.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.munmusic.app.R
import com.munmusic.app.cast.Speakers
import com.munmusic.app.collection.CollectionRepository
import com.munmusic.app.library.LibraryRepository
import com.munmusic.app.library.Track
import com.munmusic.app.loudness.LoudnessRepository
import com.munmusic.app.playback.PlayerConnection
import com.munmusic.app.transfer.TransferState
import com.munmusic.app.ui.collection.AddToPlaylistSheet
import com.munmusic.app.ui.collection.pendingAdd
import com.munmusic.app.ui.collection.tryChange
import com.munmusic.app.ui.library.MenuAction
import com.munmusic.app.ui.library.TrackMenu
import com.munmusic.app.ui.player.MiniPlayer
import com.munmusic.app.ui.player.NowPlayingScreen
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Khung của app: các màn hình thư viện, thanh phát thu nhỏ bên dưới, và Đang phát trượt lên trên. */
@Composable
fun MunApp(
    library: LibraryRepository,
    player: PlayerConnection,
    collection: CollectionRepository,
    speakers: Speakers,
    loudness: LoudnessRepository,
    transfer: StateFlow<TransferState>,
    onTransfer: (on: Boolean) -> Unit,
) {
    val state by player.state.collectAsStateWithLifecycle()
    val current = state.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<Pair<Track, List<MenuAction>>?>(null) }
    // Giữ id để hộp chọn playlist còn nguyên khi xoay máy.
    var addingId by rememberSaveable { mutableStateOf<Long?>(null) }
    val favoriteKeys by collection.knownFavoriteKeys.collectAsStateWithLifecycle(null)

    val snackbars = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    fun announce(text: String) {
        snackbars.currentSnackbarData?.dismiss()
        scope.launch { snackbars.showSnackbar(text) }
    }

    val failed = stringResource(R.string.collection_failed)
    fun act(block: suspend CollectionRepository.() -> Unit) {
        scope.launch { if (!collection.tryChange(block)) announce(failed) }
    }

    // Báo một lần: database hỏng thì lần đọc nào cũng lỗi, xoay máy cũng không báo lại.
    val readFailures by collection.readFailures.collectAsStateWithLifecycle()
    var readErrorShown by rememberSaveable { mutableStateOf(false) }
    val readFailed = stringResource(R.string.read_failed)
    LaunchedEffect(readFailures.isNotEmpty()) {
        if (readFailures.isNotEmpty() && !readErrorShown) {
            readErrorShown = true
            announce(readFailed)
        }
    }

    LaunchedEffect(state.message) {
        state.message?.let {
            player.messageShown(it)
            announce(it)
        }
    }
    LaunchedEffect(current == null) {
        if (current == null) expanded = false
    }
    var transferAsked by rememberSaveable { mutableStateOf(false) }
    AskForNotifications(state.isPlaying || transferAsked)

    Box {
        Scaffold(
            contentWindowInsets = WindowInsets(0),
            // Không có thanh thu nhỏ thì thông báo tự chừa thanh điều hướng.
            snackbarHost = {
                if (!expanded) {
                    SnackbarHost(
                        snackbars,
                        if (current == null) {
                            Modifier.windowInsetsPadding(
                                WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
                            )
                        } else {
                            Modifier
                        },
                    )
                }
            },
            bottomBar = {
                if (current != null) {
                    MiniPlayer(
                        track = current,
                        isPlaying = state.isPlaying,
                        onOpen = { expanded = true },
                        onTogglePlay = player::togglePlay,
                        onNext = player::next,
                    )
                }
            },
        ) { insets ->
            // Màn hình con không chừa lề đáy lần nữa cho phần thanh thu nhỏ đã chiếm.
            MunNavHost(
                library = library,
                collection = collection,
                loudness = loudness,
                act = ::act,
                transfer = transfer,
                onTransfer = { on ->
                    onTransfer(on)
                    if (on) transferAsked = true
                },
                modifier = Modifier.padding(insets).consumeWindowInsets(insets),
                playingId = current?.id,
                onPlay = player::play,
                onMore = { track, extras -> menuFor = track to extras },
            )
            // Phải đăng ký ngay sau NavHost: cái đăng ký sau được hỏi trước, nên Back đóng Đang phát
            // thay vì lùi màn hình nằm khuất bên dưới. Scaffold dựng phần này sau mọi thứ ngoài nó.
            BackHandler(enabled = expanded) { expanded = false }
        }

        AnimatedVisibility(
            visible = expanded && current != null,
            enter = slideInVertically { it },
            exit = slideOutVertically { it },
        ) {
            if (current != null) {
                NowPlayingScreen(
                    track = current,
                    state = state,
                    player = player,
                    speakers = speakers,
                    favorite = isFavorite(current, favoriteKeys),
                    onToggleFavorite = { act { toggleFavorite(current) } },
                    onClose = { expanded = false },
                )
            }
        }
        // Đang phát có nút ở đáy, nên thông báo hiện phía trên.
        if (expanded) {
            SnackbarHost(
                snackbars,
                Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 48.dp),
            )
        }
    }

    val playingNext = stringResource(R.string.playing_next)
    val addedToQueue = stringResource(R.string.added_to_queue)
    menuFor?.let { (track, extras) ->
        TrackMenu(
            track = track,
            onPlayNext = {
                player.playNext(track)
                announce(playingNext)
            },
            onAddToQueue = {
                player.addToQueue(track)
                announce(addedToQueue)
            },
            onAddToPlaylist = { addingId = track.id },
            onDismiss = { menuFor = null },
            extras = extras,
        )
    }

    val index by library.index.collectAsStateWithLifecycle()
    val loaded by library.loaded.collectAsStateWithLifecycle()
    LaunchedEffect(addingId, index, loaded) { addingId = pendingAdd(addingId, index, loaded) }
    // Đợi menu đóng xong mới mở, để không chồng hai tấm trượt.
    val adding = addingId?.takeIf { menuFor == null }?.let(index::track)
    if (adding != null) {
        val playlists by collection.playlists.collectAsStateWithLifecycle(null)
        val added = stringResource(R.string.added_to_playlist)
        playlists?.let { lists ->
            AddToPlaylistSheet(
                playlists = lists,
                onPick = { playlist ->
                    act {
                        add(playlist.id, adding)
                        announce(added.format(playlist.name))
                    }
                },
                onCreate = { name ->
                    act {
                        addToNewPlaylist(name, adding)
                        announce(added.format(name.trim()))
                    }
                },
                onDismiss = { addingId = null },
            )
        }
    }
}

/** null khi database chưa trả lời hoặc đọc không được: khi đó không có nút tim, như trên xe. */
internal fun isFavorite(track: Track, known: Set<String>?): Boolean? = known?.contains(track.key)

/**
 * Hỏi một lần khi bắt đầu có việc chạy nền ([needed]): phát nhạc hoặc nhận nhạc. Đã từ chối thì không hỏi nữa.
 * Không có quyền thì cả hai vẫn chạy, chỉ thiếu thông báo.
 */
@Composable
private fun AskForNotifications(needed: Boolean) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val activity: Activity = LocalActivity.current ?: return
    var asked by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(needed) {
        val permission = Manifest.permission.POST_NOTIFICATIONS
        if (needed && !asked &&
            activity.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED &&
            !activity.shouldShowRequestPermissionRationale(permission)
        ) {
            asked = true
            launcher.launch(permission)
        }
    }
}
