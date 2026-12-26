package com.munmusic.app.library

import java.text.Normalizer

data class Track(
    val id: Long,
    val uri: String,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    /** 0 khi bài không có số thứ tự. */
    val trackNumber: Int,
    val durationMs: Long,
    val relativePath: String,
    val displayName: String,
    /** Đổi khi file ở cùng [uri] bị thay hoặc sửa, để không dùng lại ảnh bìa cũ. */
    val fileVersion: String = "",
) {
    /** Khóa bền cho playlist, yêu thích: không đổi khi MediaStore cấp lại [id]. */
    val key: String get() = relativePath + displayName
}

data class Folder(val path: String, val tracks: List<Track>)

/**
 * Giá trị thẻ nhạc đã cắt khoảng trắng, hoặc [fallback] khi file không có thẻ đó.
 * Kết quả luôn ở dạng dựng sẵn (NFC), để cùng một tên ghi theo hai cách vẫn là một.
 */
fun cleanTag(value: String?, fallback: String): String {
    val tag = value?.trim()
    val text = if (tag.isNullOrEmpty() || tag.equals("<unknown>", ignoreCase = true)) fallback else tag
    return Normalizer.normalize(text, Normalizer.Form.NFC)
}
