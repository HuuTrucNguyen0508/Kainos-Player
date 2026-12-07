package com.universalmusic.player.data.sync

import com.universalmusic.player.data.local.createLocalContentKeyReader
import com.universalmusic.player.platform.PlaybackTrace
import java.util.concurrent.ConcurrentHashMap
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

class AndroidHomeLanVaultStore(
    context: Context,
    private val vaultRootProvider: () -> String?,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) : CheckedVaultStore {
    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver
    private val stateFile = File(appContext.filesDir, "vault-sync-state.json")
    private val contentKeyReader = createLocalContentKeyReader()
    private val keyedFiles = ConcurrentHashMap<String, VaultFileEntry>()

    override fun isConfigured(): Boolean {
        val tree = treeUri() ?: return false
        val root = DocumentFile.fromTreeUri(appContext, tree) ?: return false
        if (!root.canRead()) return false
        val hasWrite = resolver.persistedUriPermissions.any {
            it.uri == tree && it.isWritePermission
        }
        return hasWrite || root.canWrite()
    }

    override suspend fun buildIndex(deviceId: String): VaultIndexDocument = withContext(Dispatchers.IO) {
        val tree = treeUri() ?: return@withContext VaultIndexDocument(deviceId, emptyList(), loadTombstones())
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val entries = mutableListOf<VaultFileEntry>()
        walk(tree, rootId, prefix = "", into = entries)
        VaultIndexDocument(
            deviceId = deviceId,
            entries = entries.sortedBy { it.relPath },
            tombstones = loadTombstones(),
        )
    }

    override suspend fun readRange(relPath: String, start: Long, endInclusive: Long): ByteArray =
        withContext(Dispatchers.IO) {
            val doc = findDocument(relPath) ?: return@withContext ByteArray(0)
            val pfd = resolver.openFileDescriptor(doc, "r") ?: return@withContext ByteArray(0)
            pfd.use { descriptor ->
                FileInputStream(descriptor.fileDescriptor).channel.use { channel ->
                    val size = channel.size()
                    if (start < 0L || start >= size || endInclusive < start) return@withContext ByteArray(0)
                    // Bounded so the Int narrowing below can never overflow or allocate a whole file.
                    val end = minOf(endInclusive, size - 1, start + VAULT_BLOB_CHUNK_BYTES - 1)
                    val len = (end - start + 1).toInt()
                    val buf = ByteArray(len)
                    channel.position(start)
                    var read = 0
                    while (read < len) {
                        val n = channel.read(ByteBuffer.wrap(buf, read, len - read))
                        if (n < 0) break
                        read += n
                    }
                    if (read == len) buf else buf.copyOf(read)
                }
            }
        }

    override suspend fun writeRange(relPath: String, offset: Long, data: ByteArray, totalSize: Long): Boolean =
        writeCheckedRange(relPath, offset, data, totalSize, "") {}

    override suspend fun writeCheckedRange(
        relPath: String, offset: Long, data: ByteArray, totalSize: Long,
        expectedHash: String, beforePublish: suspend () -> Unit,
    ): Boolean =
        withContext(Dispatchers.IO) {
            val path = relPath.normalizeVaultRelPath()
            require(path.isNotBlank()) { "Blank vault path" }
            val tree = treeUri() ?: error("Vault root not configured")
            val parts = path.split('/')
            val fileName = parts.last()
            val parentId = ensureDirectory(tree, parts.dropLast(1), create = true)
                ?: error("Cannot create folder for $path in vault")
            val stagingName = vaultStagingName(fileName)
            // Chunks go to "<name>.kainos-part", never the final document, so an interrupted
            // transfer can't truncate or zero-pad an existing good copy.
            val stagingUri = findChild(tree, parentId, stagingName)
                ?.let { DocumentsContract.buildDocumentUriUsingTree(tree, it.documentId) }
                ?: DocumentsContract.createDocument(
                    resolver,
                    DocumentsContract.buildDocumentUriUsingTree(tree, parentId),
                    "application/octet-stream",
                    stagingName,
                )
                ?: error("Cannot create staging file for $path")
            val pfd = resolver.openFileDescriptor(stagingUri, "rw")
                ?: error("Cannot open staging file for $path")
            val received = try {
                pfd.use { descriptor ->
                    FileOutputStream(descriptor.fileDescriptor).channel.use { channel ->
                        checkVaultChunk(channel.size(), offset, data.size, totalSize)
                        // Never pre-extend: staged length is exactly the contiguous bytes received.
                        channel.truncate(offset)
                        channel.position(offset)
                        val buffer = ByteBuffer.wrap(data)
                        while (buffer.hasRemaining()) channel.write(buffer)
                        channel.force(true)
                        channel.size()
                    }
                }
            } catch (err: IllegalArgumentException) {
                runCatching { DocumentsContract.deleteDocument(resolver, stagingUri) }
                throw err
            }
            if (received != totalSize) return@withContext false
            beforePublish()
            if (expectedHash.isNotBlank()) {
                check(sha256Hex(stagingUri) == expectedHash) { "Source $relPath changed during download; sync again" }
            }
            publishVaultFile(SafVaultFolder(tree, parentId), fileName, totalSize)
            true
        }

    override suspend fun stagedSize(relPath: String): Long? = withContext(Dispatchers.IO) {
        val staging = findStaging(relPath) ?: return@withContext null
        resolver.openFileDescriptor(staging, "r")?.use { it.statSize }
    }

    override suspend fun discardStaged(relPath: String) = withContext(Dispatchers.IO) {
        val staging = findStaging(relPath) ?: return@withContext
        runCatching { DocumentsContract.deleteDocument(resolver, staging) }
        Unit
    }

    private fun sha256Hex(document: Uri): String {
        val digest = MessageDigest.getInstance("SHA-256")
        (resolver.openInputStream(document) ?: error("Cannot read $document")).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().toHex()
    }

    private inner class SafVaultFolder(private val tree: Uri, private val folderId: String) : VaultFolder {
        private val folderUri get() = DocumentsContract.buildDocumentUriUsingTree(tree, folderId)

        private fun child(name: String): ChildDoc? =
            (queryChildren(DocumentsContract.buildChildDocumentsUriUsingTree(tree, folderId))
                ?: error("Cannot list vault folder")).firstOrNull { it.displayName == name }

        private fun uri(name: String): Uri = DocumentsContract.buildDocumentUriUsingTree(
            tree,
            (child(name) ?: error("$name is not in the vault folder")).documentId,
        )

        override fun find(name: String) = child(name)?.let { VaultDocument(it.size) }

        override fun rename(from: String, to: String) {
            val document = uri(from)
            // Null only means the document id did not change.
            val renamed = DocumentsContract.renameDocument(resolver, document, to) ?: document
            if (find(to) == null && find(from) == null) DocumentsContract.renameDocument(resolver, renamed, from)
        }

        override fun create(name: String) {
            // Android's FileUtils appends the extension of any MIME type that disagrees with the
            // name, so song.aac as audio/mp4 lands on another name. Only octet-stream keeps it.
            val created = DocumentsContract.createDocument(resolver, folderUri, "application/octet-stream", name)
                ?: error("Cannot create $name in vault")
            if (find(name) == null) {
                runCatching { DocumentsContract.deleteDocument(resolver, created) }
                error("Vault provider did not keep the name $name")
            }
        }

        override fun copy(from: String, to: String) {
            if (find(to) == null) create(to)
            (resolver.openInputStream(uri(from)) ?: error("Cannot read $from")).use { input ->
                (resolver.openFileDescriptor(uri(to), "wt") ?: error("Cannot write $to")).use { descriptor ->
                    FileOutputStream(descriptor.fileDescriptor).use { output ->
                        input.copyTo(output)
                        output.channel.force(true)
                    }
                }
            }
        }

        override fun delete(name: String) {
            check(DocumentsContract.deleteDocument(resolver, uri(name))) { "Cannot delete $name from vault" }
        }

        override fun sha256(name: String) = sha256Hex(uri(name))
    }

    private fun findStaging(relPath: String): Uri? {
        val path = relPath.normalizeVaultRelPath()
        if (path.isBlank()) return null
        val tree = treeUri() ?: return null
        val parts = path.split('/')
        val parentId = ensureDirectory(tree, parts.dropLast(1), create = false) ?: return null
        val child = findChild(tree, parentId, vaultStagingName(parts.last())) ?: return null
        return DocumentsContract.buildDocumentUriUsingTree(tree, child.documentId)
    }

    override suspend fun delete(relPath: String): Boolean = withContext(Dispatchers.IO) {
        val doc = findDocument(relPath) ?: return@withContext false
        DocumentsContract.deleteDocument(resolver, doc)
    }

    override suspend fun localSize(relPath: String): Long? = withContext(Dispatchers.IO) {
        val doc = findDocument(relPath) ?: return@withContext null
        resolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_SIZE), null, null, null)
            ?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val idx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                if (idx < 0 || cursor.isNull(idx)) null else cursor.getLong(idx)
            }
    }

    override suspend fun loadTombstones(): List<VaultTombstone> = withContext(Dispatchers.IO) {
        loadVaultTombstones(stateFile, json)
    }

    override suspend fun saveTombstones(tombstones: List<VaultTombstone>) = withContext(Dispatchers.IO) {
        saveVaultTombstones(stateFile, json, tombstones)
    }

    private fun treeUri(): Uri? {
        val raw = vaultRootProvider()?.trim().orEmpty()
        if (raw.isEmpty()) return null
        return runCatching { Uri.parse(raw) }.getOrNull()
    }

    private suspend fun walk(
        treeUri: Uri,
        documentId: String,
        prefix: String,
        into: MutableList<VaultFileEntry>,
    ) {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
        val listed = queryChildren(childrenUri) ?: return
        val interrupted = listed.mapNotNull { interruptedVaultFile(it.displayName) }.toSet()
        val unsettled = interrupted.filterNot { file ->
            runCatching { recoverVaultFile(SafVaultFolder(treeUri, documentId), file) }
                .onFailure { PlaybackTrace.log(HOME_SYNC_TRACE_TAG, "vault recovery of $file failed: ${it.message}") }
                .isSuccess
        }
        val children = if (interrupted.isEmpty()) listed else queryChildren(childrenUri) ?: return
        for (child in children) {
            val name = child.displayName
            if (name.isBlank() || name == "." || name == ".." || name in unsettled) continue
            val rel = if (prefix.isEmpty()) name else "$prefix/$name"
            if (child.isDirectory) {
                walk(treeUri, child.documentId, rel.normalizeVaultRelPath(), into)
            } else {
                val ext = name.substringAfterLast('.', "").lowercase()
                if (ext !in VAULT_AUDIO_EXTENSIONS) continue
                val location = DocumentsContract.buildDocumentUriUsingTree(treeUri, child.documentId).toString()
                val old = keyedFiles[location]
                val unchanged = old != null && child.size != null && child.lastModified != null &&
                    child.lastModified > 0 && old.sizeBytes == child.size && old.mtimeMs == child.lastModified
                val key = if (unchanged) old?.contentKey else contentKeyReader?.read(location)
                // Read beside lc1 and cached the same way, so an unchanged file is not reopened.
                val headKey = if (unchanged) old?.headKey else child.size?.let { readHeadKey(location, it) }
                val entry = VaultFileEntry(
                    relPath = rel.normalizeVaultRelPath(),
                    sizeBytes = child.size ?: 0L,
                    mtimeMs = child.lastModified ?: 0L,
                    contentHash = "",
                    contentKey = key,
                    headKey = headKey,
                )
                keyedFiles[location] = entry
                into += entry
            }
        }
    }

    private fun readHeadKey(location: String, size: Long): String? = runCatching {
        resolver.openFileDescriptor(Uri.parse(location), "r")?.use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).use { it.channel.readVaultHeadKey(size) }
        }
    }.getOrNull()

    private fun findDocument(relPath: String): Uri? {
        val tree = treeUri() ?: return null
        return ensureDocument(tree, relPath.normalizeVaultRelPath(), create = false)
    }

    private fun ensureDocument(treeUri: Uri, relPath: String, create: Boolean): Uri? {
        val parts = relPath.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        var parentId = DocumentsContract.getTreeDocumentId(treeUri)
        for ((index, part) in parts.withIndex()) {
            val isLast = index == parts.lastIndex
            val existing = findChild(treeUri, parentId, part)
            if (existing != null) {
                if (isLast) {
                    return DocumentsContract.buildDocumentUriUsingTree(treeUri, existing.documentId)
                }
                parentId = existing.documentId
                continue
            }
            if (!create) return null
            val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentId)
            if (isLast) {
                val mime = mimeForAudioName(part)
                val created = DocumentsContract.createDocument(resolver, parentUri, mime, part)
                    ?: return null
                return created
            }
            val dir = DocumentsContract.createDocument(
                resolver,
                parentUri,
                DocumentsContract.Document.MIME_TYPE_DIR,
                part,
            ) ?: return null
            parentId = DocumentsContract.getDocumentId(dir)
        }
        return null
    }

    /** Returns the document id of the folder at [dirParts] under the tree root. */
    private fun ensureDirectory(treeUri: Uri, dirParts: List<String>, create: Boolean): String? {
        var parentId = DocumentsContract.getTreeDocumentId(treeUri)
        for (part in dirParts.filter { it.isNotEmpty() }) {
            val existing = findChild(treeUri, parentId, part)
            if (existing != null) {
                if (!existing.isDirectory) return null
                parentId = existing.documentId
                continue
            }
            if (!create) return null
            val dir = DocumentsContract.createDocument(
                resolver,
                DocumentsContract.buildDocumentUriUsingTree(treeUri, parentId),
                DocumentsContract.Document.MIME_TYPE_DIR,
                part,
            ) ?: return null
            parentId = DocumentsContract.getDocumentId(dir)
        }
        return parentId
    }

    private fun findChild(treeUri: Uri, parentId: String, displayName: String): ChildDoc? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        return queryChildren(childrenUri)?.firstOrNull { it.displayName == displayName }
    }

    private fun queryChildren(childrenUri: Uri): List<ChildDoc>? {
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        return resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        ChildDoc(
                            documentId = cursor.string(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
                            displayName = cursor.string(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                            mimeType = cursor.string(DocumentsContract.Document.COLUMN_MIME_TYPE),
                            size = cursor.longOrNull(DocumentsContract.Document.COLUMN_SIZE),
                            lastModified = cursor.longOrNull(DocumentsContract.Document.COLUMN_LAST_MODIFIED),
                        ),
                    )
                }
            }
        }
    }

    private fun Cursor.string(column: String): String {
        val idx = getColumnIndexOrThrow(column)
        return if (isNull(idx)) "" else getString(idx).orEmpty()
    }

    private fun Cursor.longOrNull(column: String): Long? {
        val idx = getColumnIndex(column)
        if (idx < 0 || isNull(idx)) return null
        return getLong(idx)
    }

    private fun mimeForAudioName(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "mp3" -> "audio/mpeg"
            "flac" -> "audio/flac"
            "m4a", "aac" -> "audio/mp4"
            "ogg", "oga", "opus" -> "audio/ogg"
            "wav", "wave" -> "audio/wav"
            else -> "audio/*"
        }
    }

    private data class ChildDoc(
        val documentId: String,
        val displayName: String,
        val mimeType: String,
        val size: Long?,
        val lastModified: Long?,
    ) {
        val isDirectory: Boolean
            get() = mimeType == DocumentsContract.Document.MIME_TYPE_DIR
    }
}
