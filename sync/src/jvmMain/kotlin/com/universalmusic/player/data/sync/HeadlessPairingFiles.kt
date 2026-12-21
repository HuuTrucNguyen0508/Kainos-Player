package com.universalmusic.player.data.sync

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.Platform
import java.io.ByteArrayOutputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

private const val MAX_FILE_BYTES = 4_096
private const val FILE_TYPE_MASK = 0xf000
private const val DIRECTORY = 0x4000
private const val REGULAR_FILE = 0x8000
private const val GROUP_OR_OTHER = 0x3f
private const val GROUP_OR_OTHER_WRITE = 0x12

private interface PairingLibc : Library {
    fun geteuid(): Int
    fun open(path: String, flags: Int): Int
    fun read(fd: Int, buffer: ByteArray, count: NativeLong): NativeLong
    fun close(fd: Int): Int
}

private val libc: PairingLibc by lazy {
    check(Platform.isLinux() && Files.isDirectory(Path.of("/proc/self/fd"))) {
        "Headless pairing needs Linux with /proc/self/fd available."
    }
    Native.load(Platform.C_LIBRARY_NAME, PairingLibc::class.java)
}

private val openFlags: Int by lazy {
    // O_RDONLY | O_NONBLOCK | O_CLOEXEC | O_NOFOLLOW. Linux arm64 has a different O_NOFOLLOW.
    val noFollow = when (System.getProperty("os.arch")) {
        "amd64", "x86_64" -> 0x20000
        "aarch64" -> 0x8000
        else -> error("Headless pairing is unsupported on ${System.getProperty("os.arch")}.")
    }
    noFollow or 0x800 or 0x80000
}

internal fun ensurePairingRequestDir(dir: Path) {
    val homeLan = dir.parent
    val dataDir = homeLan.parent
    Files.createDirectories(dataDir)
    checkDirectory(dataDir, GROUP_OR_OTHER_WRITE)
    createPrivateDirectory(homeLan)
    dropGroupAndOtherWrite(homeLan)
    checkDirectory(homeLan, GROUP_OR_OTHER_WRITE)
    createPrivateDirectory(dir)
    checkDirectory(dir, GROUP_OR_OTHER)
}

/**
 * `home-lan` is often created first by the device identity or hub lock under the user's umask
 * (0775 with umask 002). Tighten it only when this user owns it and its parent, already checked,
 * is not writable by anyone else, so no other user could have put it there.
 */
private fun dropGroupAndOtherWrite(dir: Path) {
    val attrs = Files.readAttributes(dir, "unix:uid,mode", NOFOLLOW_LINKS)
    val mode = attrs.getValue("mode") as Int
    if ((mode and FILE_TYPE_MASK) != DIRECTORY || attrs["uid"] != libc.geteuid()) return
    if ((mode and GROUP_OR_OTHER_WRITE) == 0) return
    val permissions = Files.getPosixFilePermissions(dir, NOFOLLOW_LINKS).apply {
        remove(java.nio.file.attribute.PosixFilePermission.GROUP_WRITE)
        remove(java.nio.file.attribute.PosixFilePermission.OTHERS_WRITE)
    }
    Files.setPosixFilePermissions(dir, permissions)
}

internal fun validatePairingRequestDir(dir: Path) {
    checkDirectory(dir.parent.parent, GROUP_OR_OTHER_WRITE)
    checkDirectory(dir.parent, GROUP_OR_OTHER_WRITE)
    checkDirectory(dir, GROUP_OR_OTHER)
}

private fun createPrivateDirectory(dir: Path) {
    try {
        Files.createDirectory(dir, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
    } catch (_: FileAlreadyExistsException) {
        // Validated by the caller before it uses the directory.
    }
}

private fun checkDirectory(dir: Path, forbiddenPermissions: Int) {
    val uid = libc.geteuid()
    val attrs = Files.readAttributes(dir, "unix:uid,mode", NOFOLLOW_LINKS)
    val mode = attrs.getValue("mode") as Int
    check((mode and FILE_TYPE_MASK) == DIRECTORY && attrs["uid"] == uid &&
        (mode and forbiddenPermissions) == 0) {
        "Headless pairing requires a directory owned by this user with private write access: $dir"
    }
}

/** Both metadata and bytes come from the same open Linux descriptor. */
internal fun readPrivatePairingFile(file: Path): String? {
    val fd = libc.open(file.toAbsolutePath().toString(), openFlags)
    if (fd < 0) return null
    try {
        // The procfs link refers to the open descriptor, even if the request path is replaced.
        val attrs = Files.readAttributes(Path.of("/proc/self/fd/$fd"), "unix:uid,mode,size")
        val mode = attrs.getValue("mode") as Int
        if ((mode and FILE_TYPE_MASK) != REGULAR_FILE || attrs["uid"] != libc.geteuid() ||
            (mode and GROUP_OR_OTHER) != 0 || (attrs["size"] as Long) > MAX_FILE_BYTES) return null

        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(MAX_FILE_BYTES + 1)
        while (bytes.size() <= MAX_FILE_BYTES) {
            val count = libc.read(fd, buffer, NativeLong((buffer.size - bytes.size()).toLong())).toInt()
            if (count < 0) return null
            if (count == 0) return bytes.toString(Charsets.UTF_8)
            bytes.write(buffer, 0, count)
        }
        return null
    } finally {
        libc.close(fd)
    }
}
