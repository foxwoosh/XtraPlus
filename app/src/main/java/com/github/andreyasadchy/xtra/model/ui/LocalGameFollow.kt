package com.github.andreyasadchy.xtra.model.ui

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "local_follows_games")
class LocalGameFollow(
    val gameId: String? = null,
    val gameSlug: String? = null,
    var gameName: String? = null,
    var boxArt: String? = null,
    @ColumnInfo(defaultValue = "twitch")
    val platform: String = "twitch",
) {

    @PrimaryKey(autoGenerate = true)
    var id = 0
}
