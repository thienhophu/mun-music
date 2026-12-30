package com.munmusic.app.ui.library

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.munmusic.app.R
import com.munmusic.app.collection.PlaylistInfo
import com.munmusic.app.collection.Read
import com.munmusic.app.library.Folder
import com.munmusic.app.library.LibraryIndex
import com.munmusic.app.library.Track
import com.munmusic.app.ui.EmptyState
import com.munmusic.app.ui.LoadingState
import com.munmusic.app.ui.collection.PlaylistsTab
import com.munmusic.app.ui.MediaRow
import com.munmusic.app.ui.theme.MunColors
import com.munmusic.app.ui.topBarInsets
import kotlinx.coroutines.launch

private enum class LibraryTab(@StringRes val title: Int) {
    Songs(R.string.tab_songs),
    Folders(R.string.tab_folders),
    Playlists(R.string.tab_playlists),
    Favorites(R.string.tab_favorites),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    index: LibraryIndex,
    loaded: Boolean,
    playingId: Long?,
    onPlay: (tracks: List<Track>, startIndex: Int) -> Unit,
    onMore: (Track) -> Unit,
    onFolder: (Folder) -> Unit,
    onSearch: () -> Unit,
    onOptions: () -> Unit,
    onAccessGranted: () -> Unit,
    playlists: List<PlaylistInfo>?,
    favorites: List<Track>?,
    onPlaylist: (id: Long) -> Unit,
    onCreatePlaylist: (name: String) -> Unit,
    readFailures: Set<Read>,
    onAddMusic: () -> Unit,
    receiving: Boolean,
) {
    val access = rememberAudioAccess(onAccessGranted)
    val pager = rememberPagerState { LibraryTab.entries.size }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(R.string.app_name),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = {
                    AddMusicButton(receiving, onAddMusic)
                    IconButton(onClick = onSearch) {
                        Icon(painterResource(R.drawable.ic_search), stringResource(R.string.search))
                    }
                    IconButton(onClick = onOptions) {
                        Icon(painterResource(R.drawable.ic_options), stringResource(R.string.options))
                    }
                },
                windowInsets = topBarInsets(),
            )
        },
    ) { insets ->
        val direction = LocalLayoutDirection.current
        val sides = PaddingValues(
            start = insets.calculateStartPadding(direction),
            end = insets.calculateEndPadding(direction),
        )
        // Danh sách cuộn được xuống dưới thanh điều hướng, nên phần đệm đáy nằm trong danh sách.
        val listPadding = PaddingValues(bottom = insets.calculateBottomPadding() + 8.dp)

        Column(Modifier.fillMaxSize().padding(top = insets.calculateTopPadding()).padding(sides)) {
            LibraryTabs(pager.currentPage) { page -> pager.animateScrollToPage(page) }
            if (!access.granted) PermissionNotice(access.request)
            HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth()) { page ->
                val tab = LibraryTab.entries[page]
                when {
                    // Lần quét đầu chưa xong thì chưa biết có bài hay không, kể cả bài trong playlist.
                    !loaded -> LoadingState()
                    tab == LibraryTab.Playlists ->
                        PlaylistsTab(
                            playlists,
                            listPadding,
                            onPlaylist,
                            onCreatePlaylist,
                            failed = Read.Playlists in readFailures,
                        )
                    tab == LibraryTab.Favorites -> when {
                        Read.Favorites in readFailures ->
                            EmptyState(stringResource(R.string.read_failed), Modifier.padding(listPadding))
                        favorites == null -> LoadingState()
                        favorites.isEmpty() -> EmptyState(
                            modifier = Modifier.padding(listPadding),
                            title = stringResource(R.string.favorites_empty),
                            detail = stringResource(R.string.favorites_empty_detail),
                        )
                        else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = listPadding) {
                            trackItems(favorites, playingId, onPlay, onMore)
                        }
                    }
                    index.tracks.isEmpty() -> EmptyState(
                        modifier = Modifier.padding(listPadding),
                        title = stringResource(R.string.library_empty),
                        detail = stringResource(
                            if (access.granted) R.string.library_empty_detail else R.string.library_empty_no_access,
                        ),
                        action = {
                            Button(onClick = onAddMusic) { Text(stringResource(R.string.transfer_title)) }
                        },
                    )
                    tab == LibraryTab.Songs -> LazyColumn(Modifier.fillMaxSize(), contentPadding = listPadding) {
                        trackItems(index.tracks, playingId, onPlay, onMore)
                    }
                    tab == LibraryTab.Folders -> FolderList(index.folders, listPadding, onFolder)
                }
            }
        }
    }
}

/** Lối vào màn hình nhận nhạc. [receiving]: đang bật, để người dùng nhớ tắt. */
@Composable
private fun AddMusicButton(receiving: Boolean, onClick: () -> Unit) {
    val on = stringResource(R.string.transfer_on)
    TextButton(
        onClick = onClick,
        colors = ButtonDefaults.textButtonColors(
            contentColor = if (receiving) MunColors.Accent else MunColors.TextPrimary,
        ),
        modifier = Modifier.semantics { if (receiving) stateDescription = on },
    ) {
        Icon(painterResource(R.drawable.ic_transfer), contentDescription = null)
        Text(stringResource(R.string.add_music), Modifier.padding(start = 8.dp), maxLines = 1)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryTabs(selected: Int, onSelect: suspend (Int) -> Unit) {
    val scope = rememberCoroutineScope()
    PrimaryTabRow(
        selectedTabIndex = selected,
        indicator = {
            TabRowDefaults.PrimaryIndicator(
                modifier = Modifier.tabIndicatorOffset(selected, matchContentSize = true),
                width = Dp.Unspecified,
                color = MunColors.Accent,
            )
        },
    ) {
        LibraryTab.entries.forEach { tab ->
            Tab(
                selected = tab.ordinal == selected,
                onClick = { scope.launch { onSelect(tab.ordinal) } },
                selectedContentColor = MunColors.Accent,
                unselectedContentColor = MunColors.TextSecondary,
                text = { Text(stringResource(tab.title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        }
    }
}

@Composable
private fun PermissionNotice(onAllow: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MunColors.Surface)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.permission_needed),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Button(onClick = onAllow) { Text(stringResource(R.string.permission_allow)) }
    }
}

@Composable
private fun FolderList(folders: List<Folder>, padding: PaddingValues, onFolder: (Folder) -> Unit) {
    val rootName = stringResource(R.string.folder_root)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
        items(folders, key = { it.path }, contentType = { "folder" }) { folder ->
            MediaRow(
                title = folderName(folder.path, rootName),
                subtitle = stringResource(R.string.joined, trackCount(folder.tracks.size), folder.path),
                onClick = { onFolder(folder) },
                leading = {
                    Icon(
                        painter = painterResource(R.drawable.ic_folder),
                        contentDescription = null,
                        tint = MunColors.TextSecondary,
                        modifier = Modifier.size(52.dp).padding(12.dp),
                    )
                },
            )
        }
    }
}

/** Tên thư mục cuối trong [path], ví dụ "Music/MunMusic/" thành "MunMusic". */
internal fun folderName(path: String, rootName: String): String =
    path.trimEnd('/').substringAfterLast('/').ifEmpty { rootName }

@Composable
internal fun trackCount(count: Int): String = pluralStringResource(R.plurals.track_count, count, count)
