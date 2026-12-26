package com.munmusic.app.ui.library

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.munmusic.app.R
import com.munmusic.app.library.Album
import com.munmusic.app.library.Artist
import com.munmusic.app.library.Folder
import com.munmusic.app.library.LibraryIndex
import com.munmusic.app.library.Track
import com.munmusic.app.ui.AlbumArt
import com.munmusic.app.ui.theme.MunColors
import kotlinx.coroutines.launch

private enum class LibraryTab(@StringRes val title: Int) {
    Songs(R.string.tab_songs),
    Albums(R.string.tab_albums),
    Artists(R.string.tab_artists),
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
    onAlbum: (Album) -> Unit,
    onArtist: (Artist) -> Unit,
    onFolder: (Folder) -> Unit,
    onSearch: () -> Unit,
    onAccessGranted: () -> Unit,
) {
    val access = rememberAudioAccess(onAccessGranted)
    val pager = rememberPagerState { LibraryTab.entries.size }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {
                    Text(stringResource(R.string.app_name), fontWeight = FontWeight.SemiBold, maxLines = 1)
                },
                actions = {
                    IconButton(onClick = onSearch) {
                        Icon(painterResource(R.drawable.ic_search), stringResource(R.string.search))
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
                    tab == LibraryTab.Playlists -> EmptyState(stringResource(R.string.playlists_empty))
                    tab == LibraryTab.Favorites -> EmptyState(stringResource(R.string.favorites_empty))
                    index.tracks.isEmpty() -> if (loaded) {
                        EmptyState(
                            title = stringResource(R.string.library_empty),
                            detail = stringResource(
                                if (access.granted) R.string.library_empty_detail else R.string.library_empty_no_access,
                            ),
                        )
                    }
                    tab == LibraryTab.Songs -> LazyColumn(Modifier.fillMaxSize(), contentPadding = listPadding) {
                        trackItems(index.tracks, playingId, onPlay, onMore)
                    }
                    tab == LibraryTab.Albums -> AlbumGrid(index.albums, listPadding, onAlbum)
                    tab == LibraryTab.Artists -> ArtistList(index.artists, listPadding, onArtist)
                    tab == LibraryTab.Folders -> FolderList(index.folders, listPadding, onFolder)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryTabs(selected: Int, onSelect: suspend (Int) -> Unit) {
    val scope = rememberCoroutineScope()
    PrimaryScrollableTabRow(
        selectedTabIndex = selected,
        edgePadding = 4.dp,
        minTabWidth = 0.dp,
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
                text = { Text(stringResource(tab.title), maxLines = 1) },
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

/** Hai cột khi cầm dọc; màn hình rộng hơn thì thêm cột để ảnh bìa không cao quá màn hình. */
private object AlbumColumns : GridCells {
    private val minCell = 180.dp

    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> {
        val count = ((availableSize + spacing) / (minCell.roundToPx() + spacing)).coerceAtLeast(2)
        val space = availableSize - spacing * (count - 1)
        return List(count) { space / count + if (it < space % count) 1 else 0 }
    }
}

@Composable
private fun AlbumGrid(albums: List<Album>, padding: PaddingValues, onAlbum: (Album) -> Unit) {
    LazyVerticalGrid(
        columns = AlbumColumns,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp, top = 16.dp, end = 16.dp, bottom = padding.calculateBottomPadding(),
        ),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        items(albums, key = { it.id }, contentType = { "album" }) { album ->
            Column(Modifier.fillMaxWidth().clickable { onAlbum(album) }) {
                AlbumArt(
                    track = album.tracks.firstOrNull(),
                    modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(4.dp)),
                )
                Text(
                    text = album.title,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 8.dp),
                )
                SecondaryText(album.artist)
            }
        }
    }
}

@Composable
private fun ArtistList(artists: List<Artist>, padding: PaddingValues, onArtist: (Artist) -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
        items(artists, key = { it.name }, contentType = { "artist" }) { artist ->
            MediaRow(
                title = artist.name,
                subtitle = trackCount(artist.tracks.size),
                onClick = { onArtist(artist) },
                leading = { AlbumArt(artist.tracks.firstOrNull(), Modifier.size(52.dp).clip(CircleShape)) },
            )
        }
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
internal fun trackCount(count: Int): String = stringResource(R.string.track_count, count)

@Composable
internal fun SecondaryText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MunColors.TextSecondary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun BackButton(onBack: () -> Unit) {
    IconButton(onClick = onBack) {
        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
    }
}

/** Thanh trên tránh cả tai thỏ khi xoay ngang. */
@Composable
internal fun topBarInsets(): WindowInsets =
    WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)

/** Thông báo ngắn giữa màn hình; cuộn được để không bị cắt khi chữ to hoặc màn hình thấp. */
@Composable
internal fun EmptyState(title: String, modifier: Modifier = Modifier, detail: String? = null) {
    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_note),
            contentDescription = null,
            tint = MunColors.TextSecondary,
            modifier = Modifier.size(48.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 16.dp),
        )
        if (detail != null) {
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MunColors.TextSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}
