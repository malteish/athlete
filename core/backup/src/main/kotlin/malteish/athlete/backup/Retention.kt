package malteish.athlete.backup

/**
 * Which files in the backup folder to remove (spec 4, Sicherung 2): all but the newest [keep] backups, and leftovers
 * of interrupted runs. A backup is written as `<name>.partial` and renamed once checked; some document providers
 * cannot rename, so a checked backup can keep its `.partial` name. Such files are listed in `checkedPartials` and
 * count as backups, not as leftovers.
 */
class BackupRetention(prefix: String, private val keep: Int) {
    private val finalName = Regex("^" + Regex.escape(prefix) + """\d{8}-\d{6}\.zip(\.enc)?$""")
    private val partialName = Regex("^" + Regex.escape(prefix) + """.*\.partial$""")

    /** Names among [names] to delete. [current] is the backup just written; it is never deleted. */
    fun stale(names: Collection<String>, checkedPartials: Set<String>, current: String): List<String> {
        val backups = names.filter { isBackup(it, checkedPartials) || it == current }
            .sortedByDescending { it.removeSuffix(PARTIAL) }
        val leftovers = names.filter { partialName.matches(it) && it !in backups }
        return backups.drop(keep).filter { it != current } + leftovers
    }

    private fun isBackup(name: String, checkedPartials: Set<String>): Boolean =
        finalName.matches(name) || (name in checkedPartials && finalName.matches(name.removeSuffix(PARTIAL)))

    companion object {
        const val PARTIAL = ".partial"
    }
}
