package com.universalmusic.player

import android.app.Application
import com.universalmusic.player.app.car.PlayerCarLibrary
import com.universalmusic.player.app.ensureAppContainer
import com.universalmusic.player.platform.CarItem
import com.universalmusic.player.platform.CarLibrary
import com.universalmusic.player.platform.initAndroidPlatform

class KainosApplication : Application(), CarLibrary {
    val container by lazy { ensureAppContainer().also { PlayerWidgets.observe(this, it) } }
    private val car = PlayerCarLibrary { container }

    override fun onCreate() {
        super.onCreate()
        initAndroidPlatform(this)
    }

    override suspend fun children(parentId: String): List<CarItem>? = car.children(parentId)
    override suspend fun item(id: String): CarItem? = car.item(id)
    override suspend fun selectPaused(id: String): Boolean = car.selectPaused(id)
    override suspend fun selectSearchPaused(query: String): Boolean = car.selectSearchPaused(query)
}
