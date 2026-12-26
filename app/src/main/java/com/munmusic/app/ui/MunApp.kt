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
import androidx.compose.foundation.layout.consumeWindowInsets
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
import com.munmusic.app.library.LibraryRepository
import com.munmusic.app.library.Track
import com.munmusic.app.playback.PlayerConnection
import com.munmusic.app.ui.library.TrackMenu
import com.munmusic.app.ui.player.MiniPlayer
import com.munmusic.app.ui.player.NowPlayingScreen
import kotlinx.coroutines.launch

/** Khung của app: các màn hình thư viện, thanh phát thu nhỏ bên dưới, và Đang phát trượt lên trên. */
@Composable
fun MunApp(library: LibraryRepository, player: PlayerConnection) {
    val state by player.state.collectAsStateWithLifecycle()
    val current = state.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<Track?>(null) }

    val snackbars = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    fun announce(text: String) {
        snackbars.currentSnackbarData?.dismiss()
        scope.launch { snackbars.showSnackbar(text) }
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
    AskForNotificationsOnFirstPlay(state.isPlaying)

    Box {
        Scaffold(
            contentWindowInsets = WindowInsets(0),
            snackbarHost = { if (!expanded) SnackbarHost(snackbars) },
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
                modifier = Modifier.padding(insets).consumeWindowInsets(insets),
                playingId = current?.id,
                onPlay = player::play,
                onMore = { menuFor = it },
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
            if (current != null) NowPlayingScreen(current, state, player, onClose = { expanded = false })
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
    menuFor?.let { track ->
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
            onDismiss = { menuFor = null },
        )
    }
}

/** Hỏi một lần ở lần phát đầu tiên; đã từ chối thì không hỏi nữa. Không có quyền thì nhạc vẫn phát. */
@Composable
private fun AskForNotificationsOnFirstPlay(isPlaying: Boolean) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val activity: Activity = LocalActivity.current ?: return
    var asked by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(isPlaying) {
        val permission = Manifest.permission.POST_NOTIFICATIONS
        if (isPlaying && !asked &&
            activity.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED &&
            !activity.shouldShowRequestPermissionRationale(permission)
        ) {
            asked = true
            launcher.launch(permission)
        }
    }
}
