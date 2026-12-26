package com.universalmusic.player.ui.screens

import com.universalmusic.player.data.history.localDays
import com.universalmusic.player.domain.failure.AppFailures
import com.universalmusic.player.domain.history.ListeningSitting
import com.universalmusic.player.platform.currentTimeMillis
import com.universalmusic.player.platform.localEpochDay
import com.universalmusic.player.platform.localUtcOffsetMs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transform

internal data class RewindEntry(
    val sitting: ListeningSitting,
    val day: String,
    val title: String,
    val time: String,
    val date: String,
) {
    val artists = sitting.topArtists.take(2).joinToString(", ")
    val summary = listOf(title, songCount(sitting.tracks.size), artists).filter { it.isNotBlank() }.joinToString(" · ")
}

/** Refresh only while Home is showing. Midnight changes relative labels without another database read. */
internal class RewindPresenter(
    changes: Flow<*>,
    listeningSittings: suspend () -> List<ListeningSitting>,
    scope: CoroutineScope,
    clock: () -> Long = ::currentTimeMillis,
) {
    private val sittings = changes.transform {
        var result: List<ListeningSitting>? = null
        AppFailures.reporting { result = listeningSittings() }
        result?.let { emit(it) }
    }
    val entries = combine(sittings, localDays(clock), ::rewindEntries)
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.WhileSubscribed(), emptyList())
}

private val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

internal fun rewindEntries(sittings: List<ListeningSitting>, today: Long): List<RewindEntry> =
    sittings.filter { it.tracks.isNotEmpty() }.sortedByDescending { it.startedAtMs }.map { sitting ->
        val start = sitting.startedAtMs
        val local = start + localUtcOffsetMs(start)
        val minutes = local.mod(86_400_000L).toInt() / 60_000
        val hour = minutes / 60
        val time = hour.toString().padStart(2, '0') + ":" + (minutes % 60).toString().padStart(2, '0')
        val (year, month, number) = utcDate(local).split('-')
        val date = "${number.toInt()} ${months[month.toInt() - 1]} $year"
        val age = today - localEpochDay(start)
        val day = when (age) {
            0L -> "Today"
            1L -> "Yesterday"
            else -> date
        }
        val relative = if (age == 1L && hour >= 19) "Last night" else day
        RewindEntry(sitting, day, "$relative, $time", time, date)
    }
