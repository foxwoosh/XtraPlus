package com.github.andreyasadchy.xtra.model.ui

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "local_follows")
class LocalChannelFollow(
    val userId: String? = null,
    var userLogin: String? = null,
    var userName: String? = null,
    var channelLogo: String? = null,
    @ColumnInfo(defaultValue = "twitch")
    val platform: String = "twitch",
) {

    @PrimaryKey(autoGenerate = true)
    var id = 0
}
