package yokai.sync

import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

actual object CategoryIdGenerator {
    actual fun deriveLegacySyncId(name: String): String {
        val normalized = name.trim().lowercase(Locale.ROOT)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(normalized.toByteArray(Charsets.UTF_8))
        val hexPrefix = digest.take(12).joinToString("") { "%02x".format(it) }
        return "legacy:$hexPrefix"
    }

    actual fun newRandomSyncId(): String = UUID.randomUUID().toString()
}
