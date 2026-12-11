package malteish.athlete.backup

/** A backup that cannot be read or written, with a reason the app can explain in plain words. */
class BackupException(val kind: Kind, message: String, cause: Throwable? = null) : Exception(message, cause) {
    enum class Kind {
        /** Not a backup of this app (neither encryption header nor ZIP with manifest). */
        NOT_A_BACKUP,

        /** The file is encrypted and no passphrase was given. */
        PASSPHRASE_REQUIRED,
        WRONG_PASSPHRASE,

        /** The file ends too early: an interrupted copy or a full disk while writing. */
        TRUNCATED,

        /** Contents do not match their checksums, sizes or references. */
        CORRUPT,

        /** Written by a newer app or in a format version this app does not know. */
        UNSUPPORTED_VERSION,

        /** Names, number of entries or unpacked size exceed the limits (spec 4, Wiederherstellung 6). */
        LIMIT_EXCEEDED,
    }
}
