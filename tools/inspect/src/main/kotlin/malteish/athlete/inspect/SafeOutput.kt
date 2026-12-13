package malteish.athlete.inspect

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest

/**
 * All files the tool writes go through here. [root] is resolved to its real path once; every later path is
 * normalised, must stay below it, and no existing component between the root and the file may be a symbolic link,
 * so neither a hostile name from the archive nor a link planted in the output folder can redirect a write.
 */
class SafeOutput(root: File) {
    val root: Path = run {
        val p = root.toPath().toAbsolutePath().normalize()
        Files.createDirectories(p)
        p.toRealPath()
    }

    /** The checked absolute path of [relative] below [root]; parent folders are created. */
    fun resolve(relative: String): Path {
        val target = root.resolve(relative).normalize()
        if (!target.startsWith(root) || target == root) throw IOException("refusing to write outside the output folder: $relative")
        var p = root
        for (part in root.relativize(target)) {
            p = p.resolve(part)
            if (Files.isSymbolicLink(p)) throw IOException("refusing to follow a symbolic link in the output folder: $p")
            if (p != target && !Files.exists(p, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(p)
        }
        return target
    }

    /** Opens [relative] for writing without following a link at the file itself. */
    fun open(relative: String): OutputStream = Files.newOutputStream(
        resolve(relative),
        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS,
    )

    fun writeText(relative: String, text: String) = open(relative).use { it.write(text.toByteArray(Charsets.UTF_8)) }

    /** A fresh, empty folder below [root] for the unpacked archive. */
    fun tempDir(prefix: String): File = Files.createTempDirectory(root, prefix).toFile()

    companion object {
        private val UUID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

        /**
         * A file-system name for an id taken from the archive: a lowercase UUID as is, anything else replaced by
         * `id-` and the first 16 hex digits of its SHA-256, so the name can never contain separators or dots.
         */
        fun safeName(id: String): String = if (UUID.matches(id)) id else
            "id-" + MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8)).take(8).joinToString("") { "%02x".format(it) }
    }
}
