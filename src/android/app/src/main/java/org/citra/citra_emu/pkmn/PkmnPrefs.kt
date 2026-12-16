package org.citra.citra_emu.pkmn

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile

object PkmnPrefs {
    private const val PREFS_NAME = "pkmn_y"
    private const val KEY_ROM_URI = "rom_uri"

    fun saveRomUri(context: Context, uri: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: SecurityException) {
            // Child document of a persisted SAF tree does not require its own grant.
        } catch (_: IllegalArgumentException) {
            // Non-persistable URI; still save string if it came from a tree.
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ROM_URI, uri.toString())
            .apply()
    }

    fun getRomUri(context: Context): Uri? {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_ROM_URI, null)
            ?.takeIf { it.isNotBlank() } ?: return null
        return Uri.parse(raw)
    }

    fun clearRomUri(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_ROM_URI)
            .apply()
    }

    fun isRomUriReadable(context: Context, uri: Uri): Boolean {
        return try {
            val doc = DocumentFile.fromSingleUri(context, uri)
            if (doc != null && doc.exists() && doc.canRead()) {
                true
            } else {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false
            }
        } catch (_: Exception) {
            false
        }
    }
}
