package com.universalmusic.player.platform

data class CarItem(val id: String, val title: String, val subtitle: String?, val playable: Boolean)

interface CarLibrary {
    suspend fun children(parentId: String): List<CarItem>?
    suspend fun item(id: String): CarItem?
    suspend fun selectPaused(id: String): Boolean
    suspend fun selectSearchPaused(query: String): Boolean
}
