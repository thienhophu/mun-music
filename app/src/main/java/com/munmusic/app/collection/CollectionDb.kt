package com.munmusic.app.collection

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

// Bài hát được nhớ bằng Track.key (thư mục + tên file), không bằng id của MediaStore.

/** [id] tăng dần và không dùng lại, nên cũng là thứ tự đánh dấu. */
@Entity(tableName = "favorites", indices = [Index("trackKey", unique = true)])
data class FavoriteRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val trackKey: String,
)

@Entity(tableName = "playlists")
data class PlaylistRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
)

/** Một chỗ trong playlist. Cùng một bài có thể chiếm hai hàng. [position] chỉ để sắp, được phép có khoảng trống. */
@Entity(
    tableName = "playlist_tracks",
    foreignKeys = [
        ForeignKey(
            entity = PlaylistRow::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("playlistId")],
)
data class PlaylistTrackRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val playlistId: Long,
    val trackKey: String,
    val position: Int,
)

@Dao
interface CollectionDao {
    @Query("SELECT trackKey FROM favorites ORDER BY id DESC")
    fun favoriteKeys(): Flow<List<String>>

    /** Trả về số hàng đã xóa: 0 nghĩa là bài chưa được đánh dấu. */
    @Query("DELETE FROM favorites WHERE trackKey = :trackKey")
    suspend fun deleteFavorite(trackKey: String): Int

    @Insert suspend fun insert(row: FavoriteRow)

    @Query("SELECT * FROM playlists ORDER BY id")
    fun playlists(): Flow<List<PlaylistRow>>

    @Insert suspend fun insert(row: PlaylistRow): Long

    @Query("UPDATE playlists SET name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    /** Các hàng trong playlist_tracks mất theo (CASCADE). */
    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun deletePlaylist(id: Long)

    @Query("SELECT * FROM playlist_tracks")
    fun allRows(): Flow<List<PlaylistTrackRow>>

    @Query("SELECT * FROM playlists ORDER BY id")
    suspend fun playlistsNow(): List<PlaylistRow>

    @Query("SELECT * FROM playlist_tracks ORDER BY position, id")
    suspend fun allRowsNow(): List<PlaylistTrackRow>

    @Query("SELECT * FROM playlist_tracks WHERE playlistId = :playlistId ORDER BY position, id")
    fun observeRows(playlistId: Long): Flow<List<PlaylistTrackRow>>

    @Query("SELECT * FROM playlist_tracks WHERE playlistId = :playlistId ORDER BY position, id")
    suspend fun rows(playlistId: Long): List<PlaylistTrackRow>

    @Query("SELECT COALESCE(MAX(position), -1) FROM playlist_tracks WHERE playlistId = :playlistId")
    suspend fun lastPosition(playlistId: Long): Int

    @Insert suspend fun insert(row: PlaylistTrackRow)

    @Query("UPDATE playlist_tracks SET position = :position WHERE id = :id")
    suspend fun setPosition(id: Long, position: Int)

    @Query("DELETE FROM playlist_tracks WHERE id = :id")
    suspend fun deleteRow(id: Long)
}

// Không có fallbackToDestructiveMigration: đổi lược đồ mà quên viết migration thì phải lỗi, không được xóa playlist.
@Database(entities = [FavoriteRow::class, PlaylistRow::class, PlaylistTrackRow::class], version = 1, exportSchema = true)
abstract class CollectionDb : RoomDatabase() {
    abstract fun dao(): CollectionDao

    companion object {
        fun open(context: Context): CollectionDb =
            Room.databaseBuilder(context, CollectionDb::class.java, "collection.db").build()
    }
}
