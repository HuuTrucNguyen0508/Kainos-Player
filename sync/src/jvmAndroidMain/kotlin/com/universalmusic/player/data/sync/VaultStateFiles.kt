package com.universalmusic.player.data.sync

import com.universalmusic.player.platform.PlaybackTrace
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val VAULT_HEAD_KEY_BYTES = 64 * 1024

/**
 * vh1 key: SHA-256 of the size (8 bytes, big-endian) and the first 64 KiB. Null if unreadable,
 * changing, or not [expectedSize] long: a pipe fd from a SAF provider reports size 0.
 */
fun FileChannel.readVaultHeadKey(expectedSize: Long): String? = runCatching {
    val size = size()
    if (size != expectedSize) return@runCatching null
    val head = ByteBuffer.allocate(minOf(size, VAULT_HEAD_KEY_BYTES.toLong()).toInt())
    while (head.hasRemaining()) {
        check(read(head, head.position().toLong()) > 0) { "File changed while reading head key" }
    }
    if (size() != size) return@runCatching null
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(ByteBuffer.allocate(8).putLong(size).array())
    digest.update(head.array())
    "vh1:" + digest.digest().toHex()
}.getOrNull()

/**
 * An unparseable state file is renamed aside and logged, so the next save cannot overwrite
 * the only copy of the tombstones. If it cannot be moved, this throws rather than lose it.
 */
internal fun loadVaultTombstones(file: File, json: Json): List<VaultTombstone> {
    if (!file.isFile) return emptyList()
    val text = file.readText()
    return try {
        json.decodeFromString<VaultSyncStateDocument>(text).tombstones
    } catch (err: IllegalArgumentException) {
        val aside = File(file.absoluteFile.parentFile, "${file.name}.corrupt-${System.currentTimeMillis()}")
        check(file.renameTo(aside)) { "Vault tombstones in $file are unreadable and could not be moved aside" }
        PlaybackTrace.log(
            HOME_SYNC_TRACE_TAG,
            "vault tombstones unreadable (${err::class.simpleName}: ${err.message?.take(120)}); kept as ${aside.name}",
        )
        emptyList()
    }
}

/** Temp file in the same folder, fsync, then rename over [file]: a kill mid-write leaves the old copy. */
internal fun saveVaultTombstones(file: File, json: Json, tombstones: List<VaultTombstone>) {
    val dir = file.absoluteFile.parentFile
    dir.mkdirs()
    val doc = VaultSyncStateDocument(tombstones = mergeTombstones(tombstones, emptyList()))
    val tmp = File.createTempFile("${file.name}.", ".tmp", dir)
    try {
        FileOutputStream(tmp).use { out ->
            out.write(json.encodeToString(doc).encodeToByteArray())
            out.fd.sync()
        }
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        tmp.delete()
    }
}
