package me.rerere.rikkahub.data.extensions.runtime

import android.os.Bundle
import android.os.SharedMemory
import android.system.OsConstants
import me.rerere.rikkahub.data.extensions.MiniAppStorageRules

/**
 * Only the host's migration and readback calls may transfer a full persisted record.
 * Keep ordinary tool and SDK messages small. Large JSON stays out of Binder's transaction buffer.
 * No backing file, persisted identifier or writable mapping is shared with the other process.
 */
internal object MigrationPayload {
    const val MAX_BYTES = MiniAppStorageRules.MAX_DATA_BYTES + 32 * 1024

    fun send(data: Bundle, key: String, value: String?, migration: Boolean, deliver: () -> Unit) {
        if (!migration || value == null || value.length <= ScriptWire.MAX_TEXT) {
            data.putString(key, value)
            deliver()
            return
        }
        val bytes = value.encodeToByteArray()
        require(bytes.size in 1..MAX_BYTES)
        SharedMemory.create("evolia-record", bytes.size).use { block ->
            val buffer = block.mapReadWrite()
            try { buffer.put(bytes) } finally { SharedMemory.unmap(buffer) }
            check(block.setProtect(OsConstants.PROT_READ))
            data.putParcelable(key, block)
            deliver()
        }
    }

    @Suppress("DEPRECATION")
    fun read(data: Bundle, key: String, migration: Boolean): String? {
        val value = data.get(key)
        if (value !is SharedMemory) return value as? String
        return value.use { block ->
            require(migration && block.size in 1..MAX_BYTES)
            val buffer = block.mapReadOnly()
            val bytes = ByteArray(block.size)
            try { buffer.get(bytes) } finally { SharedMemory.unmap(buffer) }
            bytes.decodeToString(throwOnInvalidSequence = true)
        }
    }
}
