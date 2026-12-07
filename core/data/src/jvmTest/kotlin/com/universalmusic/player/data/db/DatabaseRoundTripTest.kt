package com.universalmusic.player.data.db

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.universalmusic.player.data.library.HomePinKind
import com.universalmusic.player.data.library.LibraryRepository
import com.universalmusic.player.data.library.PersistedArtist
import com.universalmusic.player.data.library.PersistedHomePin
import com.universalmusic.player.data.library.PersistedSource
import com.universalmusic.player.data.library.PersistedTrack
import com.universalmusic.player.data.library.USER_LIBRARY_FORMAT_VERSION
import com.universalmusic.player.data.library.UserLibrarySnapshot
import com.universalmusic.player.data.local.LOCAL_TAGS_VERSION
import com.universalmusic.player.data.equalizer.EqOrigin
import com.universalmusic.player.data.equalizer.StoredEq
import com.universalmusic.player.data.loudness.LoudnessOrigin
import com.universalmusic.player.data.loudness.StoredLoudness
import com.universalmusic.player.domain.playback.EqCurve
import com.universalmusic.player.domain.playback.MeasuredLoudness
import com.universalmusic.player.domain.playback.TrackEq
import com.universalmusic.player.data.local.LocalTrack
import com.universalmusic.player.data.local.StoredLocalTrack
import com.universalmusic.player.data.local.toLocalTrackOrNull
import com.universalmusic.player.data.local.toStored
import com.universalmusic.player.data.playlist.KainosPlaylistsSnapshot
import com.universalmusic.player.data.playlist.PersistedKainosPlaylist
import com.universalmusic.player.data.playlist.PersistedPlaylistEntry
import com.universalmusic.player.data.playlist.PlaylistTombstone
import com.universalmusic.player.data.session.PersistedQueueItem
import com.universalmusic.player.data.session.PublicationOrigin
import com.universalmusic.player.data.session.SessionSnapshot
import com.universalmusic.player.data.sync.HeartAction
import com.universalmusic.player.data.sync.HeartOp
import com.universalmusic.player.data.sync.LocalSyncIdentity
import com.universalmusic.player.domain.model.AudioQuality
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.model.PlaybackSource
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.QualityConfidence
import com.universalmusic.player.domain.model.QualityTier
import com.universalmusic.player.domain.model.RepeatMode
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString

class DatabaseRoundTripTest {
    @Test
    fun indexedLocalLookupHonorsConfiguredRootsAndDuplicateContent() = runTest {
        val storage = KainosStorage(openDriver = { JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also {
            KainosDatabase.Schema.create(it)
        } }, clock = { 0 })
        val cache = DbLocalLibraryScanCache(storage)
        val key = "lc1:" + "a".repeat(64)
        val first = LocalTrack("one", "One", location = "/one.flac", contentKey = key)
        val duplicate = first.copy(id = "two", location = "/two.flac")
        cache.write("roots", listOf(first, duplicate))
        assertEquals(listOf(first, duplicate), cache.findByContentKey("roots", key))
        assertTrue(cache.findByContentKey("other-roots", key).isEmpty())
        assertTrue(cache.findByContentKey("roots", "missing").isEmpty())
    }

    @Test
    fun migrationFromInstalledSchemaKeepsExistingHeartsAndAddsIdentityStorage() {
        val directory = Files.createTempDirectory("kainos-v1-migration")
        try {
            val path = directory.resolve("kainos.db")
            javaClass.getResourceAsStream("/1.db")!!.use { Files.copy(it, path) }
            val driver = JdbcSqliteDriver("jdbc:sqlite:$path")
            driver.execute(null, "INSERT INTO heart_op VALUES ('local:old','FAVORITE',10,'pc',NULL)", 0)
            KainosDatabase.Schema.migrate(driver, 1, KainosDatabase.Schema.version)
            val db = KainosDatabase(driver)
            val original = db.userLibraryQueries.selectHeartOps().executeAsOne()
            assertEquals("local:old", original.canonical_id)
            assertNull(original.local_identity_json)
            val identity = LocalSyncIdentity("lc1:" + "a".repeat(64), "song.flac")
            val op = HeartOp("local:new", HeartAction.UNFAVORITE, 20, "pc", localIdentity = identity)
            db.writeUserLibrary(UserLibrarySnapshot(heartOps = listOf(op)))
            assertEquals(op, db.readUserLibrary().heartOps.single())
            driver.close()
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun migrationFromSchemaOneThroughTwoKeepsDataAndAddsEmptyListeningTables() {
        val directory = Files.createTempDirectory("kainos-v1-v3-migration")
        try {
            val path = directory.resolve("kainos.db")
            javaClass.getResourceAsStream("/1.db")!!.use { Files.copy(it, path) }
            val driver = JdbcSqliteDriver("jdbc:sqlite:$path")
            driver.seedPreHs5Data(heartOpColumns = "'yt:2','FAVORITE',10,'pc',NULL")
            KainosDatabase.Schema.migrate(driver, 1, 2)
            assertEquals(listOf(1L, 12_000L), driver.row("SELECT current_index, position_ms FROM session_state"))
            assertEquals(listOf("yt:2", null), driver.row("SELECT canonical_id, local_identity_json FROM heart_op"))
            KainosDatabase.Schema.migrate(driver, 2, KainosDatabase.Schema.version)
            driver.assertMigratedPreHs5Data()
            driver.close()
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun migrationFromThePreHs5SchemaKeepsDataAndRestoresTheSessionLocally() {
        val directory = Files.createTempDirectory("kainos-v2-v3-migration")
        try {
            val path = directory.resolve("kainos.db")
            javaClass.getResourceAsStream("/2.db")!!.use { Files.copy(it, path) }
            val driver = JdbcSqliteDriver("jdbc:sqlite:$path")
            driver.seedPreHs5Data(heartOpColumns = "'yt:2','FAVORITE',10,'pc',NULL,'{}'")
            KainosDatabase.Schema.migrate(driver, 2, KainosDatabase.Schema.version)
            driver.assertMigratedPreHs5Data()
            driver.close()
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun migrationFromDeployedSchemaFiveKeepsListeningRowsAndDefaultsShuffleOff() {
        val directory = Files.createTempDirectory("kainos-v5-v6-migration")
        try {
            val path = directory.resolve("kainos.db")
            javaClass.getResourceAsStream("/5.db")!!.use { Files.copy(it, path) }
            JdbcSqliteDriver("jdbc:sqlite:$path").use { driver ->
                driver.execute(null, "INSERT INTO local_listening VALUES (0, 7, 1000, NULL, NULL, 42000, 1000, 0, 'hash')", 0)
                driver.execute(null, "INSERT INTO local_listening_export VALUES (0, 7, 1000, NULL)", 0)
                driver.execute(null, "INSERT INTO peer_listening VALUES ('phone', 3, 900, '{}', '', NULL)", 0)
                KainosDatabase.Schema.migrate(driver, 5, KainosDatabase.Schema.version)
                assertEquals(listOf(7L, 1000L, 42000L, 0L), driver.row("SELECT revision, last_active_at_ms, position_ms, shuffle FROM local_listening"))
                assertEquals(listOf(7L, 1000L), driver.row("SELECT revision, last_active_at_ms FROM local_listening_export"))
                assertEquals(listOf("phone", 3L, 900L), driver.row("SELECT device_id, revision, last_active_at_ms FROM peer_listening"))
                assertEquals(listOf("ok"), driver.row("SELECT * FROM pragma_integrity_check"))
                assertEquals(0L, driver.row("SELECT count(*) FROM pragma_foreign_key_check").single())
            }
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun migrationFromSchemaSixKeepsLibraryRowsAndAddsAnEmptyPlayHistory() = runTest {
        val directory = Files.createTempDirectory("kainos-v6-v7-migration")
        try {
            val path = directory.resolve("kainos.db")
            javaClass.getResourceAsStream("/6.db")!!.use { Files.copy(it, path) }
            val driver = JdbcSqliteDriver("jdbc:sqlite:$path")
            listOf(
                "INSERT INTO favorite VALUES (0, 'local:hearted')",
                "INSERT INTO recent_track VALUES (0, 'yt:1', '{}')",
                "INSERT INTO local_listening_export VALUES (0, 7, 1000, NULL)",
            ).forEach { driver.execute(null, it, 0) }
            KainosDatabase.Schema.migrate(driver, 6, KainosDatabase.Schema.version)
            assertEquals(listOf(0L, "local:hearted"), driver.row("SELECT position, canonical_id FROM favorite"))
            assertEquals(listOf("yt:1", "{}"), driver.row("SELECT canonical_id, track_json FROM recent_track"))
            assertEquals(listOf(7L, 1000L), driver.row("SELECT revision, last_active_at_ms FROM local_listening_export"))
            assertEquals(0L, driver.count("play_event"))
            assertEquals(0L, driver.count("play_history_track"))
            assertEquals(listOf("ok"), driver.row("SELECT * FROM pragma_integrity_check"))
            val store = DbPlayHistoryStore(KainosStorage(openDriver = { driver }, clock = { 0 }))
            val track = com.universalmusic.player.domain.model.Track("local:hearted", "Hearted", emptyList())
            store.record(com.universalmusic.player.data.history.PlayEvent(track, 5_000, 60_000, completed = true), keepSinceMs = 0)
            assertEquals(mapOf("local:hearted" to 5_000L), store.read(10_000).lastPlayedAtMs)
            driver.close()
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun migrationFromSchemaSevenKeepsTheSpotifyAccountAndPinsAndAddsNoPinTombstones() = runTest {
        val directory = Files.createTempDirectory("kainos-v7-v8-migration")
        try {
            val path = directory.resolve("kainos.db")
            javaClass.getResourceAsStream("/7.db")!!.use { Files.copy(it, path) }
            val driver = JdbcSqliteDriver("jdbc:sqlite:$path")
            val pin = PersistedHomePin("pin:1", HomePinKind.KAINOS_PLAYLIST, "kainos:playlist:a", title = "A")
            listOf(
                "INSERT INTO library_meta VALUES (0, 'account-a')",
                "INSERT INTO home_pin VALUES (0, 'pin:1', 'KAINOS_PLAYLIST', 'kainos:playlist:a', '${storageJson.encodeToString(pin)}')",
            ).forEach { driver.execute(null, it, 0) }
            KainosDatabase.Schema.migrate(driver, 7, KainosDatabase.Schema.version)
            assertEquals(listOf("account-a", 0L, ""), driver.row("SELECT spotify_account_id, pin_order_revision, pin_order_device_id FROM library_meta"))
            assertEquals(0L, driver.count("home_pin_tombstone"))
            assertEquals(listOf("ok"), driver.row("SELECT * FROM pragma_integrity_check"))
            val snapshot = DbUserLibraryStore(KainosStorage(openDriver = { driver }, clock = { 0 })).read()
            assertEquals("account-a", snapshot.spotifyAccountId)
            assertEquals(listOf(pin), snapshot.homePins)
            assertEquals(com.universalmusic.player.data.library.HomePinStamp(), snapshot.homePinOrderStamp)
            driver.close()
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun migrationFromSchemaEightReadsTheOldSessionWithoutRadioAndThenKeepsTheRadio() {
        val directory = Files.createTempDirectory("kainos-v8-v9-migration")
        try {
            val path = directory.resolve("kainos.db")
            javaClass.getResourceAsStream("/8.db")!!.use { Files.copy(it, path) }
            JdbcSqliteDriver("jdbc:sqlite:$path").use { driver ->
                val item = PersistedQueueItem("q1", track("spotify:1", "One"))
                listOf(
                    "INSERT INTO session_state VALUES (0, 0, 0, 'OFF', '[]', 3000, 'LOCAL', NULL)",
                    "INSERT INTO session_queue_item VALUES (0, 'q1', 'spotify:1', '${storageJson.encodeToString(item.track)}')",
                ).forEach { driver.execute(null, it, 0) }
                KainosDatabase.Schema.migrate(driver, 8, KainosDatabase.Schema.version)
                val db = KainosDatabase(driver)
                val old = SessionSnapshot(items = listOf(item), positionMs = 3000)
                assertEquals(old, db.readSessionSnapshot())

                db.writeSessionSnapshot(old.copy(radio = ProviderId.SPOTIFY), cached = null)
                assertEquals(old.copy(radio = ProviderId.SPOTIFY), db.readSessionSnapshot())

                driver.execute(null, "UPDATE session_state SET radio_provider = 'SOUNDCLOUD'", 0)
                assertEquals(old, db.readSessionSnapshot())
                assertEquals(listOf("ok"), driver.row("SELECT * FROM pragma_integrity_check"))
            }
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun pinUnpinsAndTheLastReorderSurviveARestart() = runTest {
        val directory = Files.createTempDirectory("kainos-pin-sync-restart")
        try {
            val path = directory.resolve("kainos.db")
            var now = 1_000L
            fun library() = LibraryRepository(
                scope = this, store = DbUserLibraryStore(KainosStorage(openDriver = { fileDriver(path) }, clock = { 0 })),
                clock = { now }, deviceIdProvider = { "pc" },
            )
            val first = library()
            first.load(activeSpotifyAccountId = "account-a")
            first.pinHome(HomePinKind.KAINOS_PLAYLIST, "kainos:playlist:a", title = "a")
            now += 10
            first.pinHome(HomePinKind.KAINOS_PLAYLIST, "kainos:playlist:b", title = "b")
            now += 10
            first.moveHomePin(first.homePins.value.last().id, -1)
            now += 10
            first.unpinHome(first.homePins.value.last().id)
            first.flush()

            val reloaded = library()
            reloaded.load(activeSpotifyAccountId = "account-a")
            val doc = reloaded.exportHomePinsSyncDocument()
            assertEquals(listOf("kainos:playlist:b"), doc.pins.map { it.targetId })
            assertEquals(
                listOf(com.universalmusic.player.data.library.HomePinTombstone(
                    HomePinKind.KAINOS_PLAYLIST, "kainos:playlist:a", com.universalmusic.player.data.library.HomePinStamp(1_030, "pc"),
                )),
                doc.tombstones,
            )
            assertEquals(com.universalmusic.player.data.library.HomePinStamp(1_020, "pc"), doc.orderStamp)
            assertEquals("account-a", doc.spotifyAccountId)
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun migrationFromTheHs5SchemaKeepsListeningRowsAndAddsAnEmptyDeliveryTable() {
        val directory = Files.createTempDirectory("kainos-v3-v4-migration")
        try {
            val path = directory.resolve("kainos.db")
            javaClass.getResourceAsStream("/3.db")!!.use { Files.copy(it, path) }
            val driver = JdbcSqliteDriver("jdbc:sqlite:$path")
            listOf(
                "INSERT INTO local_listening_export VALUES (0, 7, 1000, 'UNSUPPORTED_TRACK')",
                "INSERT INTO peer_listening VALUES ('kainos-phone', 3, 900, '{}', '', NULL)",
                "INSERT INTO handoff_applied VALUES ('kainos-phone', 2, 5)",
            ).forEach { driver.execute(null, it, 0) }
            KainosDatabase.Schema.migrate(driver, 3, KainosDatabase.Schema.version)
            assertEquals(listOf("ok"), driver.row("SELECT * FROM pragma_integrity_check"))
            assertEquals(listOf(7L, 1000L, "UNSUPPORTED_TRACK"), driver.row("SELECT revision, last_active_at_ms, unavailable_reason FROM local_listening_export"))
            assertEquals(listOf("kainos-phone", 3L, 900L), driver.row("SELECT device_id, revision, last_active_at_ms FROM peer_listening"))
            assertEquals(listOf("kainos-phone", 2L, 5L), driver.row("SELECT device_id, revision, local_revision FROM handoff_applied"))
            assertEquals(0L, driver.count("listening_delivery"))
            assertEquals(0L, driver.count("listening_refusal"))
            driver.close()
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun migrationFromSchemaNineKeepsScanRowsAsUnreadTagsAndThenStoresTags() {
        val directory = Files.createTempDirectory("kainos-v9-v10-migration")
        try {
            val path = directory.resolve("kainos.db")
            javaClass.getResourceAsStream("/9.db")!!.use { Files.copy(it, path) }
            JdbcSqliteDriver("jdbc:sqlite:$path").use { driver ->
                val scanned = LocalTrack(
                    "saf", "RuLe", artists = listOf("Ado"), album = "Downloads", location = "content://tree/document/rule.flac",
                    contentLength = 10, fileModifiedEpochMs = 20, contentKey = "lc1:" + "c".repeat(64),
                )
                val json = storageJson.encodeToString(scanned.toStored())
                listOf(
                    "INSERT INTO local_scan VALUES ('folders', 1)",
                    "INSERT INTO local_track VALUES (0, 'saf', '${scanned.location}', 10, 20, '${scanned.contentKey}', '$json')",
                ).forEach { driver.execute(null, it, 0) }

                KainosDatabase.Schema.migrate(driver, 9, KainosDatabase.Schema.version)
                val db = KainosDatabase(driver)
                assertEquals(listOf(scanned), db.readLocalScan("folders"))

                val tagged = scanned.copy(
                    album = "Kyogen", albumArtist = "Ado", trackNumber = 4, discNumber = 1, year = 2022, genre = "J-Pop",
                    tagsVersion = LOCAL_TAGS_VERSION,
                    previousAlbumIds = listOf("local-album:ado|downloads|abc"),
                )
                db.writeLocalScan("folders", listOf(tagged), 2)
                assertEquals(listOf(tagged), db.readLocalScan("folders"))
                assertEquals(
                    listOf("Ado", 4L, 1L, 2022L, "J-Pop", 1L),
                    driver.row("SELECT album_artist, track_number, disc_number, release_year, genre, tags_version FROM local_track"),
                )
                assertEquals(listOf("ok"), driver.row("SELECT * FROM pragma_integrity_check"))
            }
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun migrationFromSchemaNineAddsAnEmptyLoudnessTableThatSurvivesARestart() = runTest {
        val directory = Files.createTempDirectory("kainos-v9-loudness-migration")
        try {
            val path = directory.resolve("kainos.db")
            javaClass.getResourceAsStream("/9.db")!!.use { Files.copy(it, path) }
            JdbcSqliteDriver("jdbc:sqlite:$path").use { driver ->
                KainosDatabase.Schema.migrate(driver, 9, KainosDatabase.Schema.version)
                // What the app's driver records after migrating, so reopening it below does not create the schema again.
                driver.execute(null, "PRAGMA user_version = ${KainosDatabase.Schema.version}", 0)
                assertEquals(0L, driver.count("track_loudness"))
                assertEquals(listOf("ok"), driver.row("SELECT * FROM pragma_integrity_check"))
            }
            val measured = StoredLoudness("/m/a.flac", 10, 20, MeasuredLoudness(-12.6, 1.0), 300_106, "album:a",
                MeasuredLoudness(-13.1, 1.0))
            val failed = StoredLoudness("/m/broken.flac", 5, 6, track = null)
            val synced = StoredLoudness("content://tree/a.flac", 10, 99, MeasuredLoudness(-9.5, -0.5), origin = LoudnessOrigin.SYNCED)
            DbLoudnessStore(KainosStorage(openDriver = { fileDriver(path) }, clock = { 0 })).upsert(listOf(measured, failed, synced))
            val reopened = DbLoudnessStore(KainosStorage(openDriver = { fileDriver(path) }, clock = { 0 }))
            assertEquals(setOf(measured, failed, synced), reopened.readAll().toSet())
            reopened.upsert(listOf(measured.copy(album = null)))
            assertEquals(measured.copy(album = null), reopened.readAll().single { it.location == measured.location })
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun migrationFromSchemaTenAddsAnEmptyEqTableThatSurvivesARestart() = runTest {
        val directory = Files.createTempDirectory("kainos-v10-eq-migration")
        try {
            val path = directory.resolve("kainos.db")
            javaClass.getResourceAsStream("/10.db")!!.use { Files.copy(it, path) }
            JdbcSqliteDriver("jdbc:sqlite:$path").use { driver ->
                val hearts = driver.count("favorite")
                KainosDatabase.Schema.migrate(driver, 10, KainosDatabase.Schema.version)
                driver.execute(null, "PRAGMA user_version = ${KainosDatabase.Schema.version}", 0)
                assertEquals(0L, driver.count("track_eq"))
                assertEquals(hearts, driver.count("favorite"))
                assertEquals(listOf("ok"), driver.row("SELECT * FROM pragma_integrity_check"))
            }
            val warm = EqCurve.rounded(listOf(2.0, 1.5, 0.0, 0.0, -0.5, 0.0, 0.0, -1.0, -2.0, -3.5))
            val mine = EqCurve.rounded(listOf(0.0, 6.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, -12.0))
            val measured = StoredEq("/m/a.flac", 10, 20, EqOrigin.MEASURED, TrackEq(warm))
            val unreadable = StoredEq("/m/broken.flac", 5, 6, EqOrigin.MEASURED, TrackEq())
            val edited = StoredEq("content://tree/a.flac", 10, 99, EqOrigin.SYNCED, TrackEq(warm, mine, 1_700_000_000_000))
            val reset = StoredEq("content://tree/b.flac", null, null, null, TrackEq(null, null, 42))
            DbEqStore(KainosStorage(openDriver = { fileDriver(path) }, clock = { 0 })).upsert(listOf(measured, unreadable, edited, reset))
            val reopened = DbEqStore(KainosStorage(openDriver = { fileDriver(path) }, clock = { 0 }))
            assertEquals(setOf(measured, unreadable, edited, reset), reopened.readAll().toSet())
            reopened.upsert(listOf(edited.copy(eq = TrackEq(warm, null, 1_700_000_000_001))))
            assertEquals(TrackEq(warm, null, 1_700_000_000_001), reopened.readAll().single { it.location == edited.location }.eq)
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun migrationFromSchemaNineAddsSpotifyLibraryAndSkipTablesThatSurviveARestart() = runTest {
        val directory = Files.createTempDirectory("kainos-v9-l2c-migration")
        try {
            val path = directory.resolve("kainos.db")
            javaClass.getResourceAsStream("/9.db")!!.use { Files.copy(it, path) }
            JdbcSqliteDriver("jdbc:sqlite:$path").use { driver ->
                KainosDatabase.Schema.migrate(driver, 9, KainosDatabase.Schema.version)
                driver.execute(null, "PRAGMA user_version = ${KainosDatabase.Schema.version}", 0)
                listOf("spotify_library_state", "spotify_liked_track", "spotify_playlist", "spotify_playlist_track", "home_sync_skip")
                    .forEach { assertEquals(0L, driver.count(it)) }
                assertEquals(listOf("ok"), driver.row("SELECT * FROM pragma_integrity_check"))
            }
            val song = Track("spotify:track:a", "A", artists = emptyList(), sources = listOf(PlaybackSource(ProviderId.SPOTIFY, "a", isPlayable = true,
                handle = PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, "a", null))))
            val liked = com.universalmusic.player.data.spotify.SavedLikedSongs(
                listOf(com.universalmusic.player.data.spotify.SavedLikedTrack("a", "2026-11-11T10:00:00Z", song)), 1, 0, 7,
            )
            DbSpotifyLibraryStore(KainosStorage(openDriver = { fileDriver(path) }, clock = { 0 })).saveLiked("me", liked)
            val skip = com.universalmusic.player.data.sync.SkippedCopy(
                "pc", com.universalmusic.player.data.sync.SkippedCopyKind.CACHED_AUDIO, "yt:abc",
                com.universalmusic.player.data.sync.VaultCopyDirection.TO_LOCAL, "5:tok", "Download offline copy: A", 5, 9,
            )
            DbHomeSyncSkipStore(KainosStorage(openDriver = { fileDriver(path) }, clock = { 0 })).skip(listOf(skip))
            assertEquals(liked, DbSpotifyLibraryStore(KainosStorage(openDriver = { fileDriver(path) }, clock = { 0 })).load("me")!!.liked)
            assertEquals(listOf(skip), DbHomeSyncSkipStore(KainosStorage(openDriver = { fileDriver(path) }, clock = { 0 })).skipped("pc"))
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun contentKeyPassOnlyWritesChangedScanRows() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        val db = memoryDatabase(driver)
        val first = LocalTrack("first", "First", location = "/first.flac")
        val second = LocalTrack("second", "Second", location = "/second.flac", contentKey = "lc1:second")
        db.writeLocalScan("folders", listOf(first, second), 1)
        for (event in listOf("UPDATE", "DELETE")) {
            driver.execute(null, "CREATE TRIGGER protect_scan_${event.lowercase()} BEFORE $event ON local_track WHEN OLD.id = 'second' BEGIN SELECT RAISE(ABORT, 'unchanged scan row'); END", 0)
        }
        val keyed = first.copy(contentKey = "lc1:first")
        db.writeLocalScan("folders", listOf(keyed, second), 2)
        assertEquals(listOf(keyed, second), db.readLocalScan("folders"))
        driver.close()
    }

    @Test
    fun changingRecentsDoesNotRewriteFavoritesRememberedOrPins() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        val db = memoryDatabase(driver)
        val first = UserLibrarySnapshot(
            favoriteIds = listOf("yt:favorite"),
            remembered = listOf(track("yt:favorite", "Favorite")),
            recents = listOf(track("yt:old", "Old")),
            homePins = listOf(PersistedHomePin("pin", HomePinKind.KAINOS_PLAYLIST, "playlist", "Playlist")),
        )
        db.writeUserLibrary(first)
        for (table in listOf("favorite", "remembered_track", "home_pin")) {
            for (operation in listOf("INSERT", "UPDATE", "DELETE")) {
                driver.execute(null,
                    "CREATE TRIGGER guard_${table}_${operation} BEFORE $operation ON $table " +
                        "BEGIN SELECT RAISE(ABORT, 'unrelated library row changed'); END", 0)
            }
        }
        val next = first.copy(recents = listOf(track("yt:new", "New")))
        db.writeUserLibrary(next)
        assertEquals(next, db.readUserLibrary())
        driver.close()
    }

    @Test
    fun editingOnePlaylistKeepsOtherPlaylistsAndTheirEntriesUntouched() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        val db = memoryDatabase(driver)
        val first = KainosPlaylistsSnapshot(playlists = listOf(
            PersistedKainosPlaylist("edited", "Edited", entries = listOf(PersistedPlaylistEntry("one", track("yt:one", "One")))),
            PersistedKainosPlaylist("untouched", "Untouched", entries = listOf(PersistedPlaylistEntry("two", track("yt:two", "Two")))),
        ))
        db.writeKainosPlaylists(first)
        for ((table, key) in listOf("playlist" to "id", "playlist_entry" to "playlist_id")) {
            for (operation in listOf("UPDATE", "DELETE")) {
                driver.execute(null,
                    "CREATE TRIGGER guard_${table}_${operation} BEFORE $operation ON $table " +
                        "WHEN OLD.$key = 'untouched' BEGIN SELECT RAISE(ABORT, 'unrelated playlist changed'); END", 0)
            }
        }
        val next = first.copy(playlists = listOf(first.playlists[0].copy(
            title = "Renamed", entries = first.playlists[0].entries + PersistedPlaylistEntry("three", track("yt:three", "Three")),
        ), first.playlists[1]))
        db.writeKainosPlaylists(next)
        assertEquals(next, db.readKainosPlaylists())
        driver.close()
    }

    @Test
    fun userLibraryRoundTripPreservesOrderAndSecondWriteReplaces() {
        val db = memoryDatabase()
        assertEquals(UserLibrarySnapshot(), db.readUserLibrary())

        val first = UserLibrarySnapshot(
            version = 1,
            spotifyAccountId = "acct-1",
            favoriteIds = listOf("mm", "aa"),
            heartOps = listOf(
                HeartOp("aa", HeartAction.UNFAVORITE, 2L, "phone", spotifyAccountId = null),
                HeartOp("mm", HeartAction.FAVORITE, 9L, "pc", spotifyAccountId = "acct-1"),
            ),
            remembered = listOf(track("yt:2", "Two"), track("yt:1", "One")),
            recents = listOf(track("local:9", "Recent")),
            homePins = listOf(
                PersistedHomePin(
                    id = "pin:z",
                    kind = HomePinKind.LOCAL_FOLDER,
                    targetId = "/music/z",
                    title = "Zed",
                    subtitle = "folder",
                ),
                PersistedHomePin(
                    id = "pin:a",
                    kind = HomePinKind.KAINOS_PLAYLIST,
                    targetId = "kainos:playlist:a",
                    title = "A",
                    artworkUrl = "https://example/a.jpg",
                ),
            ),
        )
        db.writeUserLibrary(first)
        assertEquals(first.copy(version = USER_LIBRARY_FORMAT_VERSION), db.readUserLibrary())

        val second = UserLibrarySnapshot(favoriteIds = listOf("only"))
        db.writeUserLibrary(second)
        assertEquals(second, db.readUserLibrary())
    }

    @Test
    fun playlistsRoundTripPreservesOrderTombstonesAndSecondWriteReplaces() {
        val db = memoryDatabase()
        val first = KainosPlaylistsSnapshot(
            playlists = listOf(
                PersistedKainosPlaylist(
                    id = "kainos:playlist:b",
                    title = "Bee",
                    entries = listOf(
                        PersistedPlaylistEntry("e1", track("yt:1", "One")),
                        PersistedPlaylistEntry("e2", track("yt:2", "Two")),
                    ),
                    createdAtMs = 10,
                    updatedAtMs = 20,
                    revision = 3,
                    deviceId = "pc",
                ),
                PersistedKainosPlaylist(
                    id = "kainos:playlist:a",
                    title = "Aye",
                    entries = listOf(PersistedPlaylistEntry("e3", track("local:1", "Local"))),
                    createdAtMs = 1,
                    updatedAtMs = 2,
                    revision = 4,
                    deviceId = "phone",
                ),
            ),
            tombstones = listOf(
                PlaylistTombstone("kainos:playlist:gone-a", 5, "pc", 100),
                PlaylistTombstone("kainos:playlist:gone-b", 6, "phone", 200),
            ),
        )
        db.writeKainosPlaylists(first)
        assertEquals(first, db.readKainosPlaylists())

        val second = KainosPlaylistsSnapshot(
            playlists = listOf(
                PersistedKainosPlaylist(id = "kainos:playlist:only", title = "Only", revision = 1, deviceId = "pc"),
            ),
        )
        db.writeKainosPlaylists(second)
        assertEquals(second, db.readKainosPlaylists())
    }

    @Test
    fun sessionRoundTripPreservesShuffleRepeatPositionAndSecondWriteReplaces() {
        val db = memoryDatabase()
        assertEquals(SessionSnapshot(), db.readSessionSnapshot())

        val first = SessionSnapshot(
            items = listOf(
                PersistedQueueItem("q1", track("yt:1", "One")),
                PersistedQueueItem("q2", track("yt:2", "Two")),
                PersistedQueueItem("q3", track("local:3", "Three")),
            ),
            currentIndex = 2,
            shuffle = true,
            repeat = RepeatMode.ALL.name,
            shuffleOrder = listOf(2, 0, 1),
            positionMs = 15_000,
        )
        db.writeSessionSnapshot(first, cached = null)
        assertEquals(first, db.readSessionSnapshot())

        val second = SessionSnapshot(
            items = listOf(PersistedQueueItem("q9", track("yt:9", "Nine"))),
            currentIndex = 0,
            shuffle = false,
            repeat = RepeatMode.ONE.name,
            positionMs = 4,
        )
        db.writeSessionSnapshot(second, cached = null)
        assertEquals(second, db.readSessionSnapshot())
    }

    @Test
    fun sessionWriteWithUnchangedQueueOnlyReplacesTheStateRow() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        val db = memoryDatabase(driver)
        val first = session(currentIndex = 0, cachedAtMs = 5)
        db.writeSessionSnapshot(first, cached = null)

        val skipped = session(currentIndex = 1, cachedAtMs = 99)
        assertEquals(1, driver.changesDuring { db.writeSessionSnapshot(skipped, cached = null) })
        assertEquals(first.copy(currentIndex = 1), db.readSessionSnapshot())
        driver.close()
    }

    @Test
    fun sessionWriteWithOneRenamedTrackOnlyUpdatesThatRowAndState() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        val db = memoryDatabase(driver)
        val first = session(currentIndex = 0, cachedAtMs = 5)
        db.writeSessionSnapshot(first, cached = null)

        val renamed = first.copy(items = first.items.mapIndexed { index, item ->
            item.copy(track = item.track.copy(title = if (index == 1) "Renamed" else item.track.title, cachedAtMs = 99))
        })
        assertEquals(2L, driver.changesDuring { db.writeSessionSnapshot(renamed, cached = null) })
        val expected = first.copy(items = first.items.mapIndexed { index, item ->
            if (index == 1) renamed.items[index] else item
        })
        assertEquals(expected, db.readSessionSnapshot())
        driver.close()
    }

    @Test
    fun sessionStoreRechecksQueueWrittenByAnotherConnection() = runTest {
        val directory = Files.createTempDirectory("kainos-session-two-connections")
        val firstDriver = fileDriver(directory.resolve("kainos.db"))
        val otherDriver = fileDriver(directory.resolve("kainos.db"))
        try {
            val first = PrivateSnapshotWriter(KainosStorage(openDriver = { firstDriver }, clock = { 0 }))
            val other = PrivateSnapshotWriter(KainosStorage(openDriver = { otherDriver }, clock = { 0 }))
            val original = session(currentIndex = 0, cachedAtMs = 5)
            first.write(original)
            val competing = SessionSnapshot(items = listOf(PersistedQueueItem("b1", track("yt:b1", "Other"))))
            other.write(competing)
            assertEquals(competing, first.read(), "the competing queue must commit before the original writer restores it")
            first.write(original.copy(currentIndex = 1))
            assertEquals(original.copy(currentIndex = 1), other.read())
        } finally {
            otherDriver.close()
            firstDriver.close()
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun sessionStoreRechecksMetadataChangedByAnotherConnection() = runTest {
        val directory = Files.createTempDirectory("kainos-session-two-writers-metadata")
        val firstDriver = fileDriver(directory.resolve("kainos.db"))
        val otherDriver = fileDriver(directory.resolve("kainos.db"))
        try {
            val first = PrivateSnapshotWriter(KainosStorage(openDriver = { firstDriver }, clock = { 0 }))
            val other = PrivateSnapshotWriter(KainosStorage(openDriver = { otherDriver }, clock = { 0 }))
            val original = session(currentIndex = 0, cachedAtMs = 5)
            first.write(original)
            first.write(original)
            val edited = original.copy(items = original.items.map { it.copy(track = it.track.copy(title = "Changed")) })
            other.write(edited)
            assertEquals(edited, first.read(), "the competing metadata must commit before the original writer restores it")
            first.write(original.copy(currentIndex = 1))
            assertEquals(original.copy(currentIndex = 1), other.read())
        } finally {
            otherDriver.close()
            firstDriver.close()
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun sessionStoreKeepsDurationAndArtworkChangesInQueueEquality() = runTest {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        KainosDatabase.Schema.create(driver)
        try {
            val store = PrivateSnapshotWriter(KainosStorage(openDriver = { driver }, clock = { 0 }))
            val original = session(currentIndex = 0, cachedAtMs = 5)
            store.write(original)
            store.write(original)
            val changed = original.copy(items = original.items.mapIndexed { index, item ->
                if (index == 0) item.copy(track = item.track.copy(durationMs = 202_000, artworkUrl = "file:///new-cover.jpg")) else item
            })
            val before = driver.totalChanges()
            store.write(changed)
            assertEquals(3L, driver.totalChanges() - before, "one queue row, the state row and the writer receipt")
            assertEquals(changed, store.read())
            val skipped = changed.copy(currentIndex = 1)
            val afterMetadata = driver.totalChanges()
            store.write(skipped)
            assertEquals(2L, driver.totalChanges() - afterMetadata, "the state row and the writer receipt")
            assertEquals(skipped, store.read())
        } finally {
            driver.close()
        }
    }

    @Test
    fun sessionStoreReplacesUndecodableQueueWithValidSnapshot() = runTest {
        assertCorruptQueueReplaced(session(currentIndex = 1, cachedAtMs = 8))
    }

    @Test
    fun sessionStoreReplacesUndecodableQueueWithEmptySnapshot() = runTest {
        assertCorruptQueueReplaced(SessionSnapshot())
    }

    private suspend fun assertCorruptQueueReplaced(snapshot: SessionSnapshot) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        KainosDatabase.Schema.create(driver)
        try {
            driver.execute(null, "INSERT INTO session_queue_item VALUES (0, 'broken', 'yt:broken', '{bad-json')", 0)
            val store = PrivateSnapshotWriter(KainosStorage(openDriver = { driver }, clock = { 0 }))
            store.write(snapshot)
            assertEquals(snapshot, store.read())
        } finally {
            driver.close()
        }
    }

    @Test
    fun sessionStoreRetriesMetadataUpdateAfterAFailedWrite() = runTest {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        KainosDatabase.Schema.create(driver)
        try {
            val store = PrivateSnapshotWriter(KainosStorage(openDriver = { driver }, clock = { 0 }))
            val original = session(currentIndex = 0, cachedAtMs = 5)
            store.write(original)
            val changed = original.copy(items = original.items.mapIndexed { index, item ->
                if (index == 1) item.copy(track = item.track.copy(canonicalId = "local:renamed", title = "Renamed")) else item
            })
            driver.execute(null, "CREATE TRIGGER fail_state BEFORE INSERT ON session_state BEGIN SELECT RAISE(ABORT, 'disk full'); END", 0)
            assertFails { store.write(changed) }
            assertEquals(original, store.read())

            driver.execute(null, "DROP TRIGGER fail_state", 0)
            val before = driver.totalChanges()
            store.write(changed)
            assertEquals(3L, driver.totalChanges() - before, "one queue row, the state row and the writer receipt")
            assertEquals(changed, store.read())
        } finally {
            driver.close()
        }
    }

    @Test
    fun sessionStoreRewritesTheQueueAgainAfterAFailedWrite() = runTest {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        KainosDatabase.Schema.create(driver)
        val store = PrivateSnapshotWriter(KainosStorage(openDriver = { driver }, clock = { 0 }))
        val first = session(currentIndex = 0, cachedAtMs = 5)
        store.write(first)

        val reordered = first.copy(items = first.items.reversed())
        driver.execute(null, "CREATE TRIGGER fail_state BEFORE INSERT ON session_state BEGIN SELECT RAISE(ABORT, 'disk full'); END", 0)
        assertFails { store.write(reordered) }
        assertEquals(first, store.read())

        driver.execute(null, "DROP TRIGGER fail_state", 0)
        store.write(reordered.copy(currentIndex = 2))
        assertEquals(reordered.copy(currentIndex = 2), store.read())
        driver.close()
    }

    @Test
    fun localScanDistinguishesMissingConfigFromEmptyAndSecondWriteReplaces() {
        val db = memoryDatabase()
        assertNull(db.readLocalScan("folders-a"))

        val flac = LocalTrack(
            id = "id-1",
            title = "Flac",
            artists = listOf("A", "B"),
            album = "Album",
            albumGroupKey = "/music/album",
            durationMs = 180_000,
            artworkUri = "file:///cover.jpg",
            location = "/music/album/song.flac",
            contentLength = 50_000,
            quality = AudioQuality(
                tier = QualityTier.HI_RES,
                codec = "flac",
                bitrateKbps = 2400,
                sampleRateHz = 96_000,
                bitDepth = 24,
                confidence = QualityConfidence.ASSUMED,
            ),
            explicit = true,
            isrc = "USABC",
            fileModifiedEpochMs = 1_700_000_000_000,
            contentKey = "lc1:roundtrip",
        )
        val plain = LocalTrack(id = "id-2", title = "Plain", location = "/music/plain.mp3")
        db.writeLocalScan("folders-a", listOf(flac, plain), nowMs = 50)
        assertEquals(listOf(flac, plain), db.readLocalScan("folders-a"))
        assertNull(db.readLocalScan("folders-b"))
        assertEquals("lc1:roundtrip", db.localLibraryQueries.selectTracks().executeAsList().first().content_key)

        db.writeLocalScan("folders-a", emptyList(), nowMs = 60)
        assertEquals(emptyList(), db.readLocalScan("folders-a"))
        assertNull(db.readLocalScan("other"))

        db.writeLocalScan("folders-b", listOf(plain), nowMs = 70)
        assertNull(db.readLocalScan("folders-a"))
        assertEquals(listOf(plain), db.readLocalScan("folders-b"))
    }

    @Test
    fun clearDropsTheLocalScanRow() = runTest {
        val storage = KainosStorage(
            openDriver = {
                val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
                KainosDatabase.Schema.create(driver)
                driver
            },
            clock = { 1L },
        )
        val cache = DbLocalLibraryScanCache(storage)
        val track = LocalTrack(id = "id-1", title = "Plain", location = "/music/plain.mp3")
        cache.write("folders", listOf(track))
        assertEquals(listOf(track), cache.read("folders"))
        cache.clear()
        assertNull(cache.read("folders"))
    }

    @Test
    fun storedLocalTrackDropsBlankRowsAndUnknownQuality() {
        val blank = StoredLocalTrack(id = " ", title = "T", location = "/x")
        assertNull(blank.toLocalTrackOrNull())
        assertNull(StoredLocalTrack(id = "1", title = " ", location = "/x").toLocalTrackOrNull())
        assertNull(StoredLocalTrack(id = "1", title = "T", location = " ").toLocalTrackOrNull())

        val unknownTier = StoredLocalTrack(
            id = "1",
            title = "T",
            location = "/x",
            qualityTier = "NOT_A_TIER",
            qualityConfidence = "NOPE",
        ).toLocalTrackOrNull()
        assertEquals(null, unknownTier?.quality)

        val unknownConfidence = StoredLocalTrack(
            id = "1",
            title = "T",
            location = "/x",
            qualityTier = QualityTier.HIGH.name,
            qualityCodec = "mp3",
            qualityConfidence = "NOPE",
        ).toLocalTrackOrNull()
        assertEquals(QualityTier.HIGH, unknownConfidence?.quality?.tier)
        assertEquals(QualityConfidence.VERIFIED, unknownConfidence?.quality?.confidence)
        assertEquals("mp3", unknownConfidence?.quality?.codec)
    }
}

class KainosStorageImportTest {
    @Test
    fun importedDataIsReadableAndRetireRunsOnce() = runTest {
        val dir = Files.createTempDirectory("kainos-storage-import")
        try {
            val data = sampleLegacy()
            val legacy = FakeLegacy(data)
            val storage = storage(dir.resolve("kainos.db"), legacy)
            assertEquals(data.userLibrary, storage.read { it.readUserLibrary() })
            assertEquals(data.playlists, storage.read { it.readKainosPlaylists() })
            assertEquals(data.session, storage.read { it.readSessionSnapshot() })
            assertEquals(data.localScanTracks, storage.read { it.readLocalScan(data.localScanConfigKey!!) })
            storage.read { it.readUserLibrary() }
            assertEquals(1, legacy.loads)
            assertEquals(1, legacy.retires)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun newStorageOnTheSameFileDoesNotImportAgain() = runTest {
        val dir = Files.createTempDirectory("kainos-storage-once")
        try {
            val data = sampleLegacy()
            val firstLegacy = FakeLegacy(data)
            val path = dir.resolve("kainos.db")
            storage(path, firstLegacy).read { it.readUserLibrary() }

            val secondLegacy = FakeLegacy(
                LegacyJsonData(userLibrary = UserLibrarySnapshot(favoriteIds = listOf("should-not-import"))),
            )
            val second = storage(path, secondLegacy)
            assertEquals(data.userLibrary, second.read { it.readUserLibrary() })
            assertEquals(0, secondLegacy.loads)
            assertEquals(0, secondLegacy.retires)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun failedImportIsNotMarkedDoneAndTheNextOpenImports() = runTest {
        val dir = Files.createTempDirectory("kainos-storage-retry")
        try {
            val data = sampleLegacy()
            var fail = true
            val legacy = FakeLegacy(data) { fail }
            val path = dir.resolve("kainos.db")
            val first = storage(path, legacy)
            assertFails { first.read { it.readUserLibrary() } }
            assertEquals(1, legacy.loads)
            assertEquals(0, legacy.retires)

            fail = false
            val second = storage(path, legacy)
            assertEquals(data.userLibrary, second.read { it.readUserLibrary() })
            assertEquals(2, legacy.loads)
            assertEquals(1, legacy.retires)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}

class JvmLegacyJsonSourceTest {
    @Test
    fun v1UserLibraryImportsFavoritesHeartOpsAndRenamesFiles() = runTest {
        val dir = Files.createTempDirectory("kainos-legacy-json")
        try {
            dir.resolve("user-library.json.migrated").writeText("stale")
            dir.resolve("user-library.json").writeText(
                """{"version":1,"favoriteIds":["yt:song","local:file"]}""",
            )
            dir.resolve("kainos-playlists.json").writeText(
                """{"version":1,"playlists":[{"id":"kainos:playlist:imported","title":"Imported"}]}""",
            )
            val path = dir.resolve("kainos.db")
            val storage = KainosStorage(
                openDriver = { fileDriver(path) },
                legacy = JvmLegacyJsonSource(dir),
                clock = { 7L },
            )
            val store = DbUserLibraryStore(storage)
            val library = LibraryRepository(scope = this, store = store, clock = { 7L })
            library.load(null)

            assertTrue(library.isFavorite("yt:song"))
            assertTrue(library.isFavorite("local:file"))
            val heartOps = library.toSnapshot().heartOps
            assertEquals(listOf("local:file", "yt:song"), heartOps.map { it.canonicalId })
            assertTrue(
                heartOps.all {
                    it.action == HeartAction.FAVORITE &&
                        it.revision == 1L &&
                        it.deviceId == "local" &&
                        it.spotifyAccountId == null
                },
            )
            assertEquals("Imported", DbKainosPlaylistStore(storage).read().playlists.single().title)
            assertEquals(false, Files.exists(dir.resolve("user-library.json")))
            assertEquals(false, Files.exists(dir.resolve("kainos-playlists.json")))
            assertTrue(dir.resolve("user-library.json.migrated").readText().contains("yt:song"))
            assertTrue(dir.resolve("kainos-playlists.json.migrated").readText().contains("Imported"))
            assertEquals(false, Files.exists(dir.resolve("playback-session.json.migrated")))
            assertEquals(false, Files.exists(dir.resolve("local-library-cache.json.migrated")))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}

private val seededSession = SessionSnapshot(
    items = listOf(PersistedQueueItem("q1", track("yt:1", "One")), PersistedQueueItem("q2", track("yt:2", "Two"))),
    currentIndex = 1,
    repeat = RepeatMode.ALL.name,
    positionMs = 12_000,
)

private fun SqlDriver.seedPreHs5Data(heartOpColumns: String) {
    val statements = listOf(
        "INSERT INTO favorite VALUES (0, 'yt:2')",
        "INSERT INTO heart_op VALUES ($heartOpColumns)",
        "INSERT INTO playlist VALUES ('p1', 0, 'Mix', 1, 2, 3, 'pc')",
        "INSERT INTO playlist_entry VALUES ('p1', 0, 'e1', 'yt:1', '${storageJson.encodeToString(track("yt:1", "One"))}')",
        "INSERT INTO session_state VALUES (0, 1, 0, 'ALL', '[]', 12000)",
    ) + seededSession.items.mapIndexed { index, item ->
        "INSERT INTO session_queue_item VALUES ($index, '${item.id}', '${item.track.canonicalId}', '${storageJson.encodeToString(item.track)}')"
    }
    statements.forEach { execute(null, it, 0) }
}

private fun SqlDriver.assertMigratedPreHs5Data() {
    val db = KainosDatabase(this)
    assertEquals(11L, KainosDatabase.Schema.version)
    assertEquals(listOf("ok"), row("SELECT * FROM pragma_integrity_check"))
    assertEquals(0L, row("SELECT count(*) FROM pragma_foreign_key_check").single())
    assertEquals(
        listOf(1L, 1L, 1L, 1L, 2L),
        listOf("favorite", "heart_op", "playlist", "playlist_entry", "session_queue_item").map(::count),
    )
    assertEquals(seededSession, db.readSessionSnapshot())
    assertEquals(PublicationOrigin.LOCAL, db.readSessionOrigin())
    assertNull(db.readLocalExport())
    assertEquals(
        List(10) { 0L },
        listOf(
            "local_listening", "local_listening_queue", "local_listening_export",
            "peer_listening", "handoff_applied", "listening_writer_receipt", "listening_delivery", "listening_refusal",
            "play_event", "play_history_track",
        ).map(::count),
    )
}

private fun SqlDriver.count(table: String): Long = row("SELECT count(*) FROM $table").single() as Long

private fun memoryDatabase(driver: SqlDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)): KainosDatabase {
    KainosDatabase.Schema.create(driver)
    return KainosDatabase(driver)
}

private fun session(currentIndex: Int, cachedAtMs: Long) = SessionSnapshot(
    items = (1..3).map { PersistedQueueItem("q$it", track("yt:$it", "Track $it").copy(cachedAtMs = cachedAtMs)) },
    currentIndex = currentIndex,
    shuffle = true,
    repeat = RepeatMode.ALL.name,
    shuffleOrder = listOf(2, 0, 1),
    positionMs = 10_000,
)

private fun SqlDriver.changesDuring(block: () -> Unit): Long {
    val before = totalChanges()
    block()
    return totalChanges() - before
}

internal fun SqlDriver.totalChanges(): Long =
    executeQuery(null, "SELECT total_changes()", { cursor ->
        cursor.next()
        QueryResult.Value(cursor.getLong(0)!!)
    }, 0).value

private fun fileDriver(path: Path): SqlDriver {
    Files.createDirectories(path.parent)
    return JdbcSqliteDriver(
        "jdbc:sqlite:$path",
        Properties().apply {
            put("foreign_keys", "true")
            put("journal_mode", "WAL")
        },
        KainosDatabase.Schema,
    )
}

private fun storage(path: Path, legacy: LegacyJsonSource) = KainosStorage(
    openDriver = { fileDriver(path) },
    legacy = legacy,
    clock = { 11L },
)

private fun sampleLegacy(): LegacyJsonData {
    val track = LocalTrack(id = "id-1", title = "Cached", location = "/music/cached.flac")
    return LegacyJsonData(
        userLibrary = UserLibrarySnapshot(
            spotifyAccountId = null,
            favoriteIds = listOf("b", "a"),
            heartOps = listOf(HeartOp("a", HeartAction.FAVORITE, 1L, "pc", spotifyAccountId = null)),
        ),
        playlists = KainosPlaylistsSnapshot(
            playlists = listOf(
                PersistedKainosPlaylist(id = "kainos:playlist:one", title = "One", revision = 1, deviceId = "pc"),
            ),
        ),
        session = SessionSnapshot(
            items = listOf(PersistedQueueItem("q", track("yt:1", "One"))),
            shuffle = true,
            repeat = RepeatMode.ALL.name,
            shuffleOrder = listOf(0),
            positionMs = 8,
        ),
        localScanConfigKey = "mode=explicit",
        localScanTracks = listOf(track),
    )
}

private fun track(id: String, title: String) = PersistedTrack(
    canonicalId = id,
    title = title,
    artists = listOf(PersistedArtist("artist:$id", title)),
    albumCanonicalId = "album:$id",
    albumTitle = "Album",
    durationMs = 1_000,
    artworkUrl = "https://example/$id.jpg",
    explicit = true,
    isrc = "ISRC$id",
    sources = listOf(
        PersistedSource(
            provider = "YOUTUBE_MUSIC",
            providerTrackId = id.substringAfter(':'),
            qualityTier = "HIGH",
            qualityCodec = "opus",
            qualityBitrateKbps = 160,
            qualitySampleRateHz = 48_000,
            qualityConfidence = "VERIFIED",
        ),
    ),
    cachedAtMs = 5,
)

private class FakeLegacy(
    private val data: LegacyJsonData,
    private val failLoad: () -> Boolean = { false },
) : LegacyJsonSource {
    var loads: Int = 0
    var retires: Int = 0

    override suspend fun load(): LegacyJsonData {
        loads += 1
        if (failLoad()) error("legacy load failed")
        return data
    }

    override fun retire() {
        retires += 1
    }
}
