package com.universalmusic.player.platform

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient

/**
 * ExoPlayer's sources: files and content URIs as before, HTTP through OkHttp. OkHttp races IPv6
 * against IPv4 (fast fallback); the default HttpURLConnection source tries IPv6 first and waits
 * out its 8 s connect timeout. On the owner's network googlevideo never answers over IPv6, so
 * every YouTube stream from a new server started about 8 s late (measured 2026-12-02).
 * Timeouts match DefaultHttpDataSource's.
 */
@OptIn(UnstableApi::class)
internal fun streamDataSourceFactory(context: Context): DataSource.Factory {
    val client = OkHttpClient.Builder()
        .fastFallback(true)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()
    return DefaultDataSource.Factory(context, OkHttpDataSource.Factory(client))
}
