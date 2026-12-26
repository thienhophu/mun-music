package com.munmusic.app.ui

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.munmusic.app.R
import com.munmusic.app.library.LibraryIndex
import com.munmusic.app.library.LibraryRepository
import com.munmusic.app.library.Track
import com.munmusic.app.ui.library.LibraryScreen
import com.munmusic.app.ui.library.SearchScreen
import com.munmusic.app.ui.library.TrackGroup
import com.munmusic.app.ui.library.TrackListScreen
import com.munmusic.app.ui.library.folderName

private const val LIBRARY = "library"
private const val SEARCH = "search"
private const val ALBUM = "album"
private const val ARTIST = "artist"
private const val FOLDER = "folder"

/** [playingId] là bài đang phát; [onPlay] nhận danh sách đang xem và vị trí bài được chọn. */
@Composable
fun MunNavHost(
    library: LibraryRepository,
    modifier: Modifier = Modifier,
    playingId: Long? = null,
    onPlay: (tracks: List<Track>, startIndex: Int) -> Unit = { _, _ -> },
    onMore: (Track) -> Unit = {},
) {
    val nav = rememberNavController()
    val index by library.index.collectAsStateWithLifecycle()
    val loaded by library.loaded.collectAsStateWithLifecycle()
    // Mọi màn hình con đều mở từ thư viện. Quay thẳng về đó thì chạm nút hai lần không ra màn hình trống.
    val back: () -> Unit = { nav.popBackStack(LIBRARY, inclusive = false) }

    NavHost(nav, startDestination = LIBRARY, modifier = modifier) {
        composable(LIBRARY) {
            LibraryScreen(
                index = index,
                loaded = loaded,
                playingId = playingId,
                onPlay = onPlay,
                onMore = onMore,
                onAlbum = { nav.openGroup(ALBUM, it.id.toString()) },
                onArtist = { nav.openGroup(ARTIST, it.name) },
                onFolder = { nav.openGroup(FOLDER, it.path) },
                onSearch = { nav.navigate(SEARCH) { launchSingleTop = true } },
                onAccessGranted = library::refresh,
            )
        }
        composable(SEARCH) {
            SearchScreen(index = index, playingId = playingId, onPlay = onPlay, onMore = onMore, onBack = back)
        }
        listOf(ALBUM, ARTIST, FOLDER).forEach { kind ->
            composable("$kind?key={key}") { entry ->
                val key = entry.arguments?.getString("key").orEmpty()
                val rootName = stringResource(R.string.folder_root)
                TrackListScreen(
                    group = remember(index, key) { index.group(kind, key, rootName) },
                    loaded = loaded,
                    playingId = playingId,
                    onPlay = onPlay,
                    onMore = onMore,
                    onBack = back,
                )
            }
        }
    }
}

// Khóa nằm sau dấu ? vì tên nghệ sĩ và đường dẫn có thể chứa "/" hoặc rỗng.
private fun NavHostController.openGroup(kind: String, key: String) =
    navigate("$kind?key=${Uri.encode(key)}") { launchSingleTop = true }

private fun LibraryIndex.group(kind: String, key: String, rootName: String): TrackGroup? = when (kind) {
    ALBUM -> albums.find { it.id.toString() == key }?.let { TrackGroup(it.title, it.artist, it.tracks) }
    ARTIST -> artists.find { it.name == key }?.let { TrackGroup(it.name, null, it.tracks) }
    else -> folders.find { it.path == key }?.let { TrackGroup(folderName(it.path, rootName), it.path, it.tracks) }
}
