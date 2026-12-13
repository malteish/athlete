package malteish.athlete.inspect

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/**
 * All files the tool writes go through here.
 *
 * The output folder is set up without following links: the nearest existing ancestor is resolved to its real path,
 * and the remaining folders are created one at a time. An output folder that is itself a symbolic link is refused.
 * Every later path is normalised, must stay below [root], and no component between [root] and the file may be a
 * link. So neither a hostile name from the archive nor a link planted in the output folder can redirect a write.
 * Every file is written as a new file: an existing one is removed first, so a hard link to it elsewhere keeps its
 * old content. [beforeCreate] receives the real output folder before anything is created, and may refuse it.
 */
class SafeOutput(dir: File, beforeCreate: (Path) -> Unit = {}) {
    val root: Path = setUp(dir.toPath().toAbsolutePath().normalize(), beforeCreate)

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

    /**
     * Creates [relative] as a new file. An existing file of that name is deleted first (only the name: another hard
     * link to it is not written through); a link there was already refused by [resolve].
     */
    fun open(relative: String): OutputStream {
        val target = resolve(relative)
        if (Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) throw IOException("refusing to replace a folder with a file: $target")
        Files.deleteIfExists(target)
        return Files.newOutputStream(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)
    }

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

        private fun setUp(wanted: Path, beforeCreate: (Path) -> Unit): Path {
            if (Files.isSymbolicLink(wanted)) throw IOException("the output folder $wanted is a symbolic link; give its real location")
            // Nearest existing ancestor (the folder itself if it exists), taken at its real location.
            var existing = wanted
            val missing = ArrayDeque<Path>()
            while (!Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
                missing.addFirst(existing.fileName)
                existing = existing.parent ?: throw IOException("no existing folder above $wanted")
            }
            // A link among the existing ancestors is the caller's own setup: it is resolved once here (a dangling
            // one fails), and the real location is what the tool reports. A link as the output folder itself was
            // refused above; the folders below the ancestor are created without following anything.
            var p = existing.toRealPath()
            if (!Files.isDirectory(p)) throw IOException("$existing is not a folder")
            beforeCreate(missing.fold(p) { acc, name -> acc.resolve(name) })
            for (name in missing) {
                p = p.resolve(name)
                Files.createDirectory(p) // fails if anything, including a link, appeared there meanwhile
                if (Files.isSymbolicLink(p) || !Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) throw IOException("could not create $p safely")
            }
            if (!Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) throw IOException("$p is not a folder")
            return p
        }

        /** Deletes [dir] and everything below it; links are deleted as links and never followed. */
        fun deleteTree(dir: File) {
            val start = dir.toPath()
            if (!Files.exists(start, LinkOption.NOFOLLOW_LINKS)) return
            if (Files.isSymbolicLink(start)) {
                Files.delete(start)
                return
            }
            Files.walkFileTree(
                start,
                object : SimpleFileVisitor<Path>() {
                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        Files.delete(file) // a link is reported as a file here (links are not followed) and removed itself
                        return FileVisitResult.CONTINUE
                    }

                    override fun postVisitDirectory(d: Path, exc: IOException?): FileVisitResult {
                        Files.delete(d)
                        return FileVisitResult.CONTINUE
                    }
                },
            )
        }
    }
}
