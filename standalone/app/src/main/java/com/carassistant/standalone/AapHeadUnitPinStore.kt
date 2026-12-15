package com.carassistant.standalone

import android.content.Context
import net.prototux.aare.aap.PinStore
import java.security.MessageDigest

/** Per-head-unit certificate pins. Unknown or changed certificates require an explicit UI action. */
internal class AapHeadUnitPinStore(context: Context) : PinStore {
    private val prefs = context.applicationContext.getSharedPreferences("aap_head_unit_pins", Context.MODE_PRIVATE)

    override fun get(peerKey: String): Set<String> =
        prefs.getStringSet(storageKey(peerKey), emptySet())?.toSet().orEmpty()

    override fun add(peerKey: String, sha256: String) {
        val key = storageKey(peerKey)
        val pins = get(peerKey).toMutableSet().apply { add(sha256.lowercase()) }
        prefs.edit().putStringSet(key, pins).apply()
    }

    private fun storageKey(peerKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(peerKey.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return "peer_$hex"
    }
}
