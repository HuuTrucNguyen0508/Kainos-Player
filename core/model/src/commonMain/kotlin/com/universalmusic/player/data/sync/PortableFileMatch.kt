package com.universalmusic.player.data.sync

import com.universalmusic.player.data.loudness.LoudnessSubject

/**
 * Finds what a peer sent about one of this device's library files: by portable `lc1:` content key
 * first, then by a basename unique on both sides whose content keys, when both are known, agree.
 */
internal class PortableFileMatch<E>(
    entries: List<E>,
    subjects: List<LoudnessSubject>,
    private val contentKey: (E) -> String?,
    private val fileName: (E) -> String,
    private val basenameUnique: (E) -> Boolean,
) {
    private val byKey = entries.filter { contentKey(it) != null }.groupBy { contentKey(it)!! }
    private val byName = entries.groupBy(fileName)
    private val localNameCounts = subjects.mapNotNull { it.fileName }.groupingBy { it }.eachCount()

    fun entryFor(subject: LoudnessSubject): E? =
        subject.contentKey?.let { byKey[it]?.singleOrNull() }
            ?: subject.fileName?.takeIf { localNameCounts[it] == 1 }?.let { name ->
                byName[name]?.singleOrNull()?.takeIf { entry ->
                    basenameUnique(entry) && (subject.contentKey == null || contentKey(entry) == null || subject.contentKey == contentKey(entry))
                }
            }
}
