package com.munmusic.app.playback

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.annotation.DrawableRes
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.SessionError
import com.munmusic.app.R
import com.munmusic.app.collection.CollectionRepository
import com.munmusic.app.collection.PlaylistInfo
import com.munmusic.app.collection.Read
import com.munmusic.app.library.Folder
import com.munmusic.app.library.LibraryIndex
import com.munmusic.app.library.Track
import com.munmusic.app.library.canReadAudio
import com.munmusic.app.lyrics.LyricsNow
import com.munmusic.app.ui.library.folderName
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull

private const val ROOT = "root"
private const val SONGS = "songs"
private const val PLAYLISTS = "playlists"
private const val FAVORITES = "favorites"
private const val FOLDERS = "folders"
private const val LYRICS = "lyrics"
private const val TRACK = "/track/"
private const val MESSAGE_PREFIX = "message/"
private const val CUT_PREFIX = "message/cut/"

/** Câu tìm dài hơn thì cắt: nó nằm trong id của từng kết quả. */
private const val MAX_QUERY = 100

/**
 * Danh sách gửi trong một gói phải nhỏ hơn mức này (byte). Media3 âm thầm cắt gói ở 256 KB; phần chừa ra là vì ở đây
 * chỉ ước lượng. [ROW_BYTES] là phần cố định của mỗi mục, ngoài chữ và địa chỉ ảnh.
 */
private const val MAX_BYTES = 220_000
private const val ROW_BYTES = 600

/** Số câu hát hiện một lúc, vừa một màn hình xe. */
private const val LYRIC_ROWS = 6

/** Dấu ở câu đang hát, và khoảng trống rộng chừng đó để các câu khác thẳng hàng. */
private const val SINGING = "▶ "
private const val NOT_SINGING = "\u2003 "

/** Danh sách đưa vào hàng chờ khi người dùng chọn một bài trên xe. */
data class CarQueue(val tracks: List<Track>, val startIndex: Int)

/**
 * Thư viện dạng cây cho Android Auto. Id do app khác gửi tới nên không tin được: id lạ hay sai dạng thì trả null.
 *
 * Id của bài gồm id danh sách chứa nó rồi tới bài: `songs/track/345`, `folder/Music%2F/track/345`. Trong playlist có
 * thêm hàng trong database, `playlist/12/track/345/77`, vì một bài có thể nằm trong playlist hai lần.
 *
 * Tab Lyrics là câu đang hát và vài câu sau, mỗi câu một mục `lyrics/<số thứ tự câu>`. Android Auto không cho mục chỉ để đọc,
 * nên chạm một câu thì mở ra chính danh sách lời đó.
 *
 * Không yêu cầu nào chờ quá [waitMs]. Không có gì để hiện vì lỗi, vì thiếu quyền hay vì chưa đọc xong thì danh sách
 * có đúng một mục nói lý do; mục đó mở ra trống.
 */
class CarLibrary(
    private val library: suspend () -> LibraryIndex,
    private val collection: CollectionRepository,
    private val context: Context,
    private val libraryChanges: Flow<LibraryIndex>,
    private val lyrics: StateFlow<LyricsNow> = MutableStateFlow(LyricsNow.NoSong),
    private val waitMs: Long = 10_000,
) {
    val root: MediaItem = container(ROOT, context.getString(R.string.app_name), MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)

    /** Android Auto thường chỉ cho bốn tab, nên Favorites nằm đầu mục Playlists. */
    private val tabs = listOf(
        tab(SONGS, R.string.tab_songs, R.drawable.ic_note, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED),
        tab(PLAYLISTS, R.string.tab_playlists, R.drawable.ic_queue, MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
        tab(FOLDERS, R.string.tab_folders, R.drawable.ic_folder, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED),
        tab(LYRICS, R.string.tab_lyrics, R.drawable.ic_lyrics, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED),
    )

    private val loading = message("loading", R.string.car_loading)
    private val noAccess = message("access", R.string.car_no_access)
    private val readFailed = message("read", R.string.read_failed)
    private val noSong = message("lyrics-no-song", R.string.car_lyrics_no_song)
    private val lyricsLoading = message("lyrics-loading", R.string.car_lyrics_loading)
    private val lyricsMissing = message("lyrics-missing", R.string.car_lyrics_missing)
    private val lyricsFailed = message("lyrics-failed", R.string.car_lyrics_failed)
    private val messages = listOf(loading, noAccess, readFailed, noSong, lyricsLoading, lyricsMissing, lyricsFailed)

    /** Trang [page] của danh sách [parentId], hoặc null nếu không có danh sách đó. Chỉ dựng item của trang được hỏi. */
    suspend fun children(parentId: String, page: Int = 0, pageSize: Int = Int.MAX_VALUE): List<MediaItem>? =
        list(parentId)?.page(page, pageSize)

    /** Phần đầu của danh sách [parentId] vừa một gói; bị cắt thì mục cuối nói rõ đang thấy bao nhiêu. */
    suspend fun childrenInOneParcel(parentId: String): List<MediaItem>? = list(parentId)?.fitting(::cutMessage)

    private suspend fun list(parentId: String): Rows<*>? = when {
        parentId == ROOT -> Rows(tabs)
        parentId.startsWith(MESSAGE_PREFIX) -> if (message(parentId) != null) Rows(emptyList()) else null
        isLyrics(parentId) -> Rows(lyricRows(lyrics.value))
        parentId != PLAYLISTS && parentId != FOLDERS && !isSongList(parentId) -> null
        else -> (withTimeoutOrNull(waitMs) { Answer(rowsOf(parentId)) } ?: Answer(Rows(listOf(loading)))).rows
    }

    /** Một mục bất kỳ trong cây, hoặc null. */
    suspend fun item(mediaId: String): MediaItem? {
        if (mediaId == ROOT) return root
        (tabs.find { it.mediaId == mediaId } ?: message(mediaId))?.let { return it }
        if (isLyrics(mediaId)) return lyricRows(lyrics.value).find { it.mediaId == mediaId }
        if (songIdOf(mediaId) != null) {
            return queueFor(mediaId)?.let { it.tracks[it.startIndex].toCarItem(mediaId) }
        }
        return withTimeoutOrNull(waitMs) {
            when (val list = songListOf(mediaId)) {
                is SongList.Playlist -> playlist(list.id)?.toCarItem()
                is SongList.InFolder -> library().folder(list.path)?.toCarItem()
                SongList.Favorites -> favoritesItem(collection.favorites.first().size)
                else -> null
            }
        }
    }

    /** Cả danh sách chứa bài [mediaId], bắt đầu từ bài đó. */
    suspend fun queueFor(mediaId: String): CarQueue? {
        val id = songIdOf(mediaId) ?: return null
        val songs = withTimeoutOrNull(waitMs) { songsIn(id.list, library()) } ?: return null
        // Hàng đã bị xóa khỏi playlist thì lấy lần xuất hiện đầu tiên của bài.
        val start = songs.rowIds.orEmpty().indexOf(id.rowId).takeIf { it >= 0 && songs.tracks[it].id == id.trackId }
            ?: songs.tracks.indexOfFirst { it.id == id.trackId }
        return if (start < 0) null else CarQueue(songs.tracks, start)
    }

    /** Mọi bài khớp với câu nói; câu trống ("mở nhạc") là mọi bài. Không có bài nào thì null. */
    suspend fun queueForSearch(query: String): CarQueue? =
        found(query)?.ifEmpty { null }?.let { CarQueue(it, 0) }

    suspend fun searchCount(query: String): Int? = found(query)?.size

    suspend fun searchResults(query: String, page: Int = 0, pageSize: Int = Int.MAX_VALUE): List<MediaItem>? =
        resultRows(query)?.page(page, pageSize)

    /** Như [childrenInOneParcel], cho kết quả tìm. */
    suspend fun searchResultsInOneParcel(query: String): List<MediaItem>? = resultRows(query)?.fitting(::cutMessage)

    private suspend fun resultRows(query: String): Rows<*>? = found(query)?.let { tracks ->
        val listId = SongList.Search(query.clean()).key
        Rows(tracks) { _, track -> track.toCarItem("$listId$TRACK${track.id}") }
    }

    /** Lý do không phát được gì để nói với người lái; [mediaId] là bài đã chọn, nếu có. */
    @OptIn(UnstableApi::class)
    suspend fun whyNothingPlays(mediaId: String?): SessionError {
        fun because(code: Int, notice: MediaItem) = SessionError(code, notice.mediaMetadata.title.toString())
        // Yêu cầu vừa rồi đã chờ đủ lâu, không chờ thêm lần nữa.
        val index = withTimeoutOrNull(100) { library() } ?: return because(SessionError.ERROR_INVALID_STATE, loading)
        val list = mediaId?.let(::songIdOf)?.list?.key ?: SONGS
        return when (val notice = noticeFor(list, index, isEmpty = true)) {
            null -> SessionError(SessionError.ERROR_BAD_VALUE, context.getString(R.string.search_empty))
            noAccess -> because(SessionError.ERROR_PERMISSION_DENIED, notice)
            else -> because(SessionError.ERROR_IO, notice)
        }
    }

    /** Đổi yêu thích không ghi được vào database. */
    @OptIn(UnstableApi::class)
    fun changeFailed() = SessionError(SessionError.ERROR_IO, context.getString(R.string.collection_failed))

    /** Thư viện lúc này, hoặc null nếu chưa đọc xong trong thời gian cho phép. */
    suspend fun index(): LibraryIndex? = withTimeoutOrNull(waitMs) { library() }

    /** Phát số mục mới mỗi khi nội dung của [parentId] thật sự đổi so với lúc bắt đầu theo dõi. */
    fun changesOf(parentId: String): Flow<Int> = flow {
        if (isLyrics(parentId)) {
            emitAll(lyrics.map(::lyricRows).distinctUntilChanged().drop(1).map { it.size })
            return@flow
        }
        val content = contentOf(parentId) ?: return@flow
        // Đọc lâu thì xe có thể đang hiện "Still reading": khi có nội dung phải báo cả lần đầu.
        val inTime = withTimeoutOrNull(waitMs / 2) { library() } != null
        if (!inTime) library()
        emitAll(content.distinctUntilChanged().drop(if (inTime) 1 else 0).map { it.size })
    }

    /** Mục giải thích cũng là nội dung: lý do hết thì xe phải tải lại, dù danh sách vẫn trống như trước. */
    private fun contentOf(parentId: String): Flow<Content>? = itemsOf(parentId)?.let { items ->
        combine(items, libraryChanges, collection.readFailures) { list, index, _ ->
            Content(noticeFor(parentId, index, isEmpty = list.size == fixedRows(parentId))?.mediaId, list)
        }
    }

    private fun itemsOf(parentId: String): Flow<List<Any>>? = when (parentId) {
        PLAYLISTS -> combine(collection.playlists, collection.favorites) { playlists, favorites -> listOf(favorites.size) + playlists }
        FOLDERS -> libraryChanges.map { index -> index.folders.map { it.path to it.tracks.size } }
        else -> when (val list = songListOf(parentId)) {
            SongList.All -> libraryChanges.map { it.tracks }
            SongList.Favorites -> collection.favorites
            is SongList.Playlist -> collection.entriesOf(list.id)
            is SongList.InFolder -> libraryChanges.map { it.folder(list.path)?.tracks.orEmpty() }
            is SongList.Search, null -> null
        }
    }

    private suspend fun rowsOf(parentId: String): Rows<*>? {
        val index = library()
        val rows = when (parentId) {
            PLAYLISTS -> Rows(
                listOf(favoritesItem(collection.favorites.first().size)) + collection.playlists.first().map { it.toCarItem() },
            )
            FOLDERS -> Rows(index.folders) { _, folder -> folder.toCarItem() }
            else -> songListOf(parentId)?.let { songsIn(it, index) }?.let { songs ->
                Rows(songs.tracks) { i, track ->
                    val row = songs.rowIds?.let { "/${it[i]}" }.orEmpty()
                    track.toCarItem("$parentId$TRACK${track.id}$row")
                }
            }
        }
        return noticeFor(parentId, index, isEmpty = rows == null || rows.size == fixedRows(parentId))?.let { Rows(listOf(it)) } ?: rows
    }

    /** Số hàng luôn có, dù chưa có nội dung nào: Favorites trong Playlists. */
    private fun fixedRows(parentId: String) = if (parentId == PLAYLISTS) 1 else 0

    /** Mục giải thích phải hiện thay cho danh sách, hoặc null. */
    private fun noticeFor(parentId: String, index: LibraryIndex, isEmpty: Boolean): MediaItem? = when {
        index.tracks.isEmpty() && (parentId == FAVORITES || tabs.any { it.mediaId == parentId }) && !context.canReadAudio() -> noAccess
        isEmpty && couldNotRead(parentId) -> readFailed
        else -> null
    }

    private suspend fun songsIn(list: SongList, index: LibraryIndex): Songs? = when (list) {
        SongList.All -> Songs(index.tracks)
        SongList.Favorites -> Songs(collection.favorites.first())
        is SongList.InFolder -> index.folder(list.path)?.let { Songs(it.tracks) }
        is SongList.Search -> Songs(index.playable(list.query))
        is SongList.Playlist -> playlist(list.id)?.let {
            val entries = collection.entriesOf(list.id).first()
            Songs(entries.map { it.track }, entries.map { it.rowId })
        }
    }

    /** [CollectionRepository] trả danh sách trống khi database lỗi; ở đây phải phân biệt với trống thật. */
    private fun couldNotRead(parentId: String): Boolean {
        val failures = collection.readFailures.value
        return when (parentId) {
            PLAYLISTS -> Read.Playlists in failures
            FAVORITES -> Read.Favorites in failures
            else -> songListOf(parentId) is SongList.Playlist && (Read.Playlists in failures || Read.Entries in failures)
        }
    }

    private suspend fun playlist(id: Long): PlaylistInfo? = collection.playlists.first().find { it.id == id }

    private suspend fun found(query: String): List<Track>? = index()?.playable(query)

    private fun LibraryIndex.folder(path: String): Folder? = folders.find { it.path == path }

    private fun isSongList(id: String) = songListOf(id).let { it != null && it !is SongList.Search }

    private fun tab(id: String, @StringRes title: Int, @DrawableRes icon: Int, type: Int) =
        container(id, context.getString(title), type, icon = icon)

    private fun message(id: String, @StringRes text: Int) =
        container("$MESSAGE_PREFIX$id", context.getString(text), MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)

    private fun cutMessage(shown: Int, total: Int) = container(
        "$CUT_PREFIX$shown/$total", context.getString(R.string.car_cut, shown, total), MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
    )

    private fun message(id: String): MediaItem? {
        val cut = id.removePrefix(CUT_PREFIX).takeIf { it != id }?.split('/')?.map { it.toIntOrNull() ?: return null }
        return if (cut?.size == 2) cutMessage(cut[0], cut[1]) else messages.find { it.mediaId == id }
    }

    /** Danh sách lời lúc này: vài câu kể từ câu đang hát, hoặc một mục nói vì sao không có. */
    private fun lyricRows(now: LyricsNow): List<MediaItem> = when (now) {
        LyricsNow.NoSong -> listOf(noSong)
        LyricsNow.Loading -> listOf(lyricsLoading)
        LyricsNow.Failed -> listOf(lyricsFailed)
        LyricsNow.Missing -> listOf(lyricsMissing)
        is LyricsNow.Following -> {
            // Sau câu cuối có thể là đoạn dạo nhạc: vẫn để câu cuối, đừng để màn hình trống.
            val lines = now.lyrics.sungFrom(now.index, LYRIC_ROWS)
                .ifEmpty { now.lyrics.sungFrom(0, Int.MAX_VALUE).takeLast(1) }
            lines.map { (i, line) ->
                val mark = if (i == now.index) SINGING else NOT_SINGING
                container("$LYRICS/$i", mark + line.text, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
            }
        }
    }

    private fun favoritesItem(count: Int) = container(
        FAVORITES, context.getString(R.string.tab_favorites), MediaMetadata.MEDIA_TYPE_PLAYLIST, songCount(count), R.drawable.ic_heart_filled,
    )

    private fun PlaylistInfo.toCarItem() =
        container(SongList.Playlist(id).key, name, MediaMetadata.MEDIA_TYPE_PLAYLIST, songCount(count), R.drawable.ic_queue)

    private fun Folder.toCarItem() = container(
        SongList.InFolder(path).key,
        folderName(path, context.getString(R.string.folder_root)),
        MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
        if (path.isEmpty()) songCount(tracks.size) else context.getString(R.string.joined, songCount(tracks.size), path),
        R.drawable.ic_folder,
    )

    private fun songCount(count: Int) = context.resources.getQuantityString(R.plurals.track_count, count, count)

    /** Mục mở ra danh sách khác, không phát trực tiếp. */
    private fun container(
        id: String,
        title: String,
        type: Int,
        subtitle: String? = null,
        @DrawableRes icon: Int? = null,
    ): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setSubtitle(subtitle)
                .setMediaType(type)
                .setArtworkUri(icon?.let(::resourceUri))
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .build(),
        )
        .build()

    private fun resourceUri(@DrawableRes id: Int): Uri = Uri.Builder()
        .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
        .authority(context.packageName)
        .appendPath(context.resources.getResourceTypeName(id))
        .appendPath(context.resources.getResourceEntryName(id))
        .build()
}

/** Chỉ những gì màn hình xe hiện: danh sách dài phải gửi qua giới hạn dữ liệu giữa hai tiến trình. */
private fun Track.toCarItem(mediaId: String): MediaItem = MediaItem.Builder()
    .setMediaId(mediaId)
    .setMediaMetadata(
        MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .setArtworkUri(artUri(this))
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .build(),
    )
    .build()

/** Danh sách có [Track] để phát, và id của nó trên xe. */
private sealed class SongList(val key: String) {
    data object All : SongList(SONGS)
    data object Favorites : SongList(FAVORITES)
    data class Playlist(val id: Long) : SongList("playlist/$id")
    data class InFolder(val path: String) : SongList("folder/${Uri.encode(path)}")
    data class Search(val query: String) : SongList("search/${Uri.encode(query)}")
}

private class SongId(val list: SongList, val trackId: Long, val rowId: Long?)

/** [rowIds] cùng thứ tự với [tracks]; chỉ playlist mới có. */
private class Songs(val tracks: List<Track>, val rowIds: List<Long>? = null)

/** Những gì đang hiện trên xe cho một danh sách: [notice] là id của mục giải thích, nếu có. */
private data class Content(val notice: String?, val items: List<Any>) {
    val size get() = if (notice == null) items.size else 1
}

/** Để null bên trong (không có danh sách) khác với null của withTimeoutOrNull (hết giờ). */
private class Answer(val rows: Rows<*>?)

private class Rows<T>(private val source: List<T>, private val toItem: (Int, T) -> MediaItem) {
    val size get() = source.size

    fun page(page: Int, size: Int): List<MediaItem>? {
        if (page < 0 || size < 1) return null
        val from = page.toLong() * size
        if (from >= source.size) return emptyList()
        val to = minOf(from + size, source.size.toLong()).toInt()
        return (from.toInt() until to).map { toItem(it, source[it]) }
    }

    /** Không dựng item quá chỗ cắt. [cut] nhận số mục còn giữ và tổng số mục. */
    fun fitting(cut: (shown: Int, total: Int) -> MediaItem): List<MediaItem> {
        val items = ArrayList<MediaItem>()
        var bytes = 0
        for (i in source.indices) {
            val item = toItem(i, source[i])
            bytes += item.estimatedBytes()
            if (bytes > MAX_BYTES) return items + cut(items.size, source.size)
            items += item
        }
        return items
    }
}

private fun isLyrics(id: String) = id == LYRICS || id.removePrefix("$LYRICS/").let { it != id && it.toIntOrNull() != null }

/** Mỗi ký tự chiếm hai byte trong gói. */
private fun MediaItem.estimatedBytes(): Int = ROW_BYTES + 2 * with(mediaMetadata) {
    listOf(mediaId, title, subtitle, artist, artworkUri).sumOf { it?.toString()?.length ?: 0 }
}

/** Bài để phát cho một câu nói; câu trống là mọi bài. */
internal fun LibraryIndex.playable(query: String): List<Track> =
    query.clean().let { if (it.isEmpty()) tracks else search(it) }

private fun String.clean() = trim().take(MAX_QUERY)

private fun Rows(items: List<MediaItem>) = Rows(items) { _, item -> item }

private fun songListOf(id: String): SongList? {
    if (id == SONGS) return SongList.All
    if (id == FAVORITES) return SongList.Favorites
    val value = id.substringAfter('/', missingDelimiterValue = "/")
    if ('/' in value) return null
    return when (id.substringBefore('/')) {
        "playlist" -> value.toLongOrNull()?.let(SongList::Playlist)
        "folder" -> SongList.InFolder(Uri.decode(value))
        "search" -> SongList.Search(Uri.decode(value).take(MAX_QUERY))
        else -> null
    }
}

private fun songIdOf(id: String): SongId? {
    val list = songListOf(id.substringBeforeLast(TRACK, missingDelimiterValue = "")) ?: return null
    val numbers = id.substringAfterLast(TRACK).split('/').map { it.toLongOrNull() ?: return null }
    if (numbers.size > (if (list is SongList.Playlist) 2 else 1)) return null
    return SongId(list, numbers[0], numbers.getOrNull(1))
}

/** Id bài của một item trong hàng chờ ("345") hoặc trong cây trên xe ("songs/track/345"). */
internal fun trackIdOf(mediaId: String): Long? = mediaId.toLongOrNull() ?: songIdOf(mediaId)?.trackId
