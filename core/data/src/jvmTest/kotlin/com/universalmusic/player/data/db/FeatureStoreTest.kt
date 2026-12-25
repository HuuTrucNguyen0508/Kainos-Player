package com.universalmusic.player.data.db

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.universalmusic.player.data.feature.FeatureOrigin
import com.universalmusic.player.data.feature.StoredFeatures
import com.universalmusic.player.data.feature.TrackFeatures
import com.universalmusic.player.data.feature.Waveform
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import java.util.Properties
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class FeatureStoreTest {
    private val directory = Files.createTempDirectory("kainos-features-db")
    private val path = directory.resolve("kainos.db")
    private val features = TrackFeatures(127.96, 0.8712, -11.2345, 6.789, 4.321, List(10) { it / 3.0 - 1.5 }, Waveform.of(List(64) { it * 4 }))

    @AfterTest fun cleanUp() { directory.toFile().deleteRecursively() }

    private fun driver() = JdbcSqliteDriver("jdbc:sqlite:$path", Properties(), KainosDatabase.Schema)
    private fun store() = DbFeatureStore(KainosStorage(openDriver = ::driver, clock = { 0 }))

    @Test fun aDatabaseFromSchemaElevenGainsAnEmptyTableThatKeepsEveryKindOfRow() = runTest {
        javaClass.getResourceAsStream("/11.db")!!.use { Files.copy(it, path) }
        JdbcSqliteDriver("jdbc:sqlite:$path").use { driver ->
            KainosDatabase.Schema.migrate(driver, 11, KainosDatabase.Schema.version)
            driver.execute(null, "PRAGMA user_version = ${KainosDatabase.Schema.version}", 0)
        }
        assertEquals(emptyList(), store().readAll())
        val rows = listOf(
            StoredFeatures("/m/a.flac", 10, 20, features, "USRC17607839", FeatureOrigin.MEASURED),
            StoredFeatures("/m/free.flac", 10, 20, features.copy(bpm = null, bpmConfidence = 0.0), null, FeatureOrigin.MEASURED),
            StoredFeatures("/m/broken.flac", 5, 6, null, null, FeatureOrigin.MEASURED),
            StoredFeatures("/m/mix.flac", 5, 6, null, "USRC17607839", FeatureOrigin.MEASURED, version = 0),
            StoredFeatures("content://tree/a.flac", null, null, features, null, FeatureOrigin.SYNCED),
        )
        store().upsert(rows)
        assertEquals(rows.toSet(), store().readAll().toSet())
        store().upsert(listOf(rows[0].copy(isrc = null)))
        assertEquals(null, store().readAll().single { it.location == "/m/a.flac" }.isrc)
    }

    @Test fun aRowItCannotReadIsLeftOutSoTheFileIsAnalysedAgain() = runTest {
        val good = StoredFeatures("/m/good.flac", 1, 2, features, null, FeatureOrigin.MEASURED)
        store().upsert(listOf(good) + listOf("origin", "bands", "waveform", "energy").map { good.copy(location = "/m/$it.flac") })
        driver().use { driver ->
            driver.execute(null, "UPDATE track_feature SET origin = 'guessed' WHERE location = '/m/origin.flac'", 0)
            driver.execute(null, "UPDATE track_feature SET bands = '1.0,2.0' WHERE location = '/m/bands.flac'", 0)
            driver.execute(null, "UPDATE track_feature SET waveform = 'zz' WHERE location = '/m/waveform.flac'", 0)
            driver.execute(null, "UPDATE track_feature SET energy_db = NULL WHERE location = '/m/energy.flac'", 0)
        }
        assertEquals(listOf(good), store().readAll())
    }
}
