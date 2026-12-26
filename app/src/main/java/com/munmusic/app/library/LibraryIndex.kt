package com.munmusic.app.library

import java.text.Collator
import java.text.Normalizer
import java.util.Locale

private const val MANY_ARTISTS = "Nhiều nghệ sĩ"

private val COMBINING_MARKS = Regex("\\p{Mn}+")
private val WHITESPACE = Regex("\\s+")

/** Thư viện đã nhóm sẵn. Không đổi sau khi tạo: nhạc thay đổi thì dựng index mới. */
class LibraryIndex(tracks: List<Track>) {
    val tracks: List<Track>
    val albums: List<Album>
    val artists: List<Artist>
    val folders: List<Folder>

    /** Chữ để tìm của từng bài, cùng thứ tự với [tracks]; bỏ dấu một lần ở đây để gõ tìm không bị khựng. */
    private val searchTexts: List<String>

    private val byId: Map<Long, Track>

    init {
        // Collator không an toàn khi nhiều luồng dùng chung, nên mỗi lần dựng index tạo một cái riêng.
        val vietnamese = Collator.getInstance(Locale.forLanguageTag("vi-VN"))
        val byTitle = Comparator<Track> { a, b -> vietnamese.compare(a.title, b.title) }
        val byTrackNumber = compareBy<Track>({ it.trackNumber == 0 }, { it.trackNumber }).then(byTitle)

        this.tracks = tracks.sortedWith(byTitle)
        searchTexts = this.tracks.map { fold("${it.title} ${it.artist} ${it.album}") }
        byId = tracks.associateBy { it.id }

        albums = this.tracks.groupBy { it.albumId }
            .map { (id, group) ->
                val artist = group.map { it.artist }.distinct().singleOrNull() ?: MANY_ARTISTS
                Album(id, group.first().album, artist, group.sortedWith(byTrackNumber))
            }
            .sortedWith { a, b -> vietnamese.compare(a.title, b.title) }
        artists = this.tracks.groupBy { it.artist }
            .map { (name, group) -> Artist(name, group) }
            .sortedWith { a, b -> vietnamese.compare(a.name, b.name) }
        folders = this.tracks.groupBy { it.relativePath }
            .map { (path, group) -> Folder(path, group) }
            .sortedWith { a, b -> vietnamese.compare(a.path, b.path) }
    }

    fun track(id: Long): Track? = byId[id]

    /** Bài có đủ mọi từ của [query] trong tên bài, nghệ sĩ hoặc album; không phân biệt dấu và hoa thường. */
    fun search(query: String): List<Track> {
        val words = fold(query).split(WHITESPACE).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        return tracks.filterIndexed { i, _ -> words.all { it in searchTexts[i] } }
    }
}

/** "Đen Vâu" thành "den vau". */
private fun fold(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFD)
        .replace(COMBINING_MARKS, "")
        .replace('đ', 'd')
        .replace('Đ', 'D')
        .lowercase(Locale.ROOT)
