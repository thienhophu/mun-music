package com.munmusic.app.library

import java.text.Collator
import java.text.Normalizer
import java.util.Locale

private val COMBINING_MARKS = Regex("\\p{Mn}+")
private val WHITESPACE = Regex("\\s+")

/** Thư viện đã nhóm sẵn. Không đổi sau khi tạo: nhạc thay đổi thì dựng index mới. */
class LibraryIndex(tracks: List<Track>) {
    val tracks: List<Track>
    val folders: List<Folder>

    /** Chữ để tìm của từng bài, cùng thứ tự với [tracks]; bỏ dấu một lần ở đây để gõ tìm không bị khựng. */
    private val searchTexts: List<String>

    private val byId: Map<Long, Track>
    private val byKey: Map<String, Track>

    init {
        val vietnamese = vietnameseCollator()
        val byTitle = Comparator<Track> { a, b -> vietnamese.compare(a.title, b.title) }

        this.tracks = tracks.sortedWith(byTitle)
        searchTexts = this.tracks.map { fold("${it.title} ${it.artist} ${it.album}") }
        byId = tracks.associateBy { it.id }
        byKey = tracks.associateBy { it.key }

        folders = this.tracks.groupBy { it.relativePath }
            .map { (path, group) -> Folder(path, group) }
            .sortedWith { a, b -> vietnamese.compare(a.path, b.path) }
    }

    fun track(id: Long): Track? = byId[id]

    /** Tìm theo [Track.key], cho playlist và yêu thích. */
    fun trackByKey(key: String): Track? = byKey[key]

    /** Bài có đủ mọi từ của [query] trong tên bài, nghệ sĩ hoặc album; không phân biệt dấu và hoa thường. */
    fun search(query: String): List<Track> {
        val words = fold(query).split(WHITESPACE).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        return tracks.filterIndexed { i, _ -> words.all { it in searchTexts[i] } }
    }
}

/** Thứ tự chữ cái tiếng Việt. Collator không an toàn khi nhiều luồng dùng chung, nên mỗi nơi tạo một cái riêng. */
fun vietnameseCollator(): Collator = Collator.getInstance(Locale.forLanguageTag("vi-VN"))

/** "Đen Vâu" thành "den vau". */
private fun fold(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFD)
        .replace(COMBINING_MARKS, "")
        .replace('đ', 'd')
        .replace('Đ', 'D')
        .lowercase(Locale.ROOT)
