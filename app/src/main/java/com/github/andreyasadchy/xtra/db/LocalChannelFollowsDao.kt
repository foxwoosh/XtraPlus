package com.github.andreyasadchy.xtra.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.github.andreyasadchy.xtra.model.ui.LocalChannelFollow

@Dao
interface LocalChannelFollowsDao {

    @Query("SELECT * FROM local_follows WHERE platform = 'twitch'")
    fun getAll(): List<LocalChannelFollow>

    @Query("SELECT * FROM local_follows WHERE platform = :platform")
    fun getAllByPlatform(platform: String): List<LocalChannelFollow>

    @Query("SELECT * FROM local_follows")
    fun getAllEveryPlatform(): List<LocalChannelFollow>

    @Query("SELECT * FROM local_follows WHERE userId = :id AND platform = 'twitch'")
    fun getById(id: String): LocalChannelFollow?

    @Query("SELECT * FROM local_follows WHERE LOWER(userLogin) = LOWER(:login) AND platform = :platform LIMIT 1")
    fun getByLoginAndPlatform(login: String, platform: String): LocalChannelFollow?

    @Insert
    fun insert(item: LocalChannelFollow)

    @Delete
    fun delete(item: LocalChannelFollow)

    @Update
    fun update(item: LocalChannelFollow)
}
