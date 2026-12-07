package com.universalmusic.player.data.equalizer

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.universalmusic.player.data.db.DbEqStore
import com.universalmusic.player.data.db.DbLocalLibraryScanCache
import com.universalmusic.player.data.db.KainosDatabase
import com.universalmusic.player.data.db.KainosStorage
import com.universalmusic.player.data.local.LocalEqPass
import com.universalmusic.player.data.local.createLocalEqAnalyzer
import com.universalmusic.player.data.local.loudnessSubject
import com.universalmusic.player.domain.playback.EqBands
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import java.io.File
import java.util.Properties
import kotlin.test.Test

/**
 * Runs the desktop EQ pass over the library a COPY of the app database lists, and writes a report
 * beside it. Never point it at the live `~/.universal-music-player/kainos.db`: it migrates and writes.
 * `./gradlew :sync:jvmTest --tests '*RealLibraryEqHarnessTest*' -Dkainos.eq.realLibrary=/path/copy.db`
 */
class RealLibraryEqHarnessTest {
    @Test fun analyseTheRealLibrary() = runBlocking {
        val copy = System.getProperty("kainos.eq.realLibrary")
        assumeTrue("set -Dkainos.eq.realLibrary to a copy of kainos.db", copy != null)
        val dbFile = File(copy!!)
        require(!dbFile.canonicalPath.contains("/.universal-music-player/")) { "Refusing the live database: $dbFile" }
        val storage = KainosStorage(openDriver = {
            JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}", Properties(), KainosDatabase.Schema)
        }, clock = System::currentTimeMillis)
        val configKey = java.sql.DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}").use { connection ->
            connection.createStatement().executeQuery("SELECT config_key FROM local_scan LIMIT 1").use { it.next(); it.getString(1) }
        }
        val tracks = DbLocalLibraryScanCache(storage).read(configKey).orEmpty()
        val subjects = tracks.map { it.loudnessSubject() }
        val repository = EqualizerRepository(DbEqStore(storage)).also { it.load() }
        val started = System.nanoTime()
        val analysed = LocalEqPass(createLocalEqAnalyzer(), repository).run(subjects)
        val seconds = (System.nanoTime() - started) / 1e9
        val rows = subjects.mapNotNull { subject -> repository.stored(subject.location)?.let { subject to it } }
        val withCurve = rows.filter { it.second.eq.auto != null }
        val report = buildString {
            appendLine("library files: ${subjects.size}; analysed now: $analysed; rows: ${rows.size}; with a curve: ${withCurve.size}; unreadable: ${rows.size - withCurve.size}")
            appendLine("time: %.1f s (%.2f s per analysed file)".format(seconds, if (analysed > 0) seconds / analysed else 0.0))
            appendLine("bands: " + (0 until EqBands.COUNT).joinToString(" ") { EqBands.label(it).padStart(5) })
            val mean = (0 until EqBands.COUNT).map { band -> withCurve.map { it.second.eq.auto!!.gainsDb[band] }.average() }
            appendLine("mean:  " + mean.joinToString(" ") { "%5.1f".format(it) })
            // Tilt: treble (4k–16k) minus bass (62–250) gain. Negative = the file was bright and got cut on top.
            fun tilt(gains: List<Double>) = gains.subList(7, 10).average() - gains.subList(1, 4).average()
            val byTilt = withCurve.sortedBy { tilt(it.second.eq.auto!!.gainsDb) }
            for ((label, pick) in listOf("brightest (most top cut)" to byTilt.take(3), "darkest (most top boost)" to byTilt.takeLast(3).reversed())) {
                appendLine(label)
                pick.forEach { (subject, row) -> appendLine("  %+5.1f %s  %s".format(tilt(row.eq.auto!!.gainsDb), row.eq.auto!!.encode(), subject.fileName)) }
            }
            appendLine("five examples")
            withCurve.filterIndexed { index, _ -> index % (withCurve.size / 5).coerceAtLeast(1) == 0 }.take(5)
                .forEach { (subject, row) -> appendLine("  ${row.eq.auto!!.encode()}  ${subject.fileName}") }
            appendLine("flat curves: ${withCurve.count { it.second.eq.auto!!.isFlat }}")
            appendLine("max boost ${withCurve.maxOf { it.second.eq.auto!!.gainsDb.max() }} dB, max cut ${withCurve.minOf { it.second.eq.auto!!.gainsDb.min() }} dB")
        }
        println(report)
        File(dbFile.parentFile, "eq-report.txt").writeText(report)
    }
}
