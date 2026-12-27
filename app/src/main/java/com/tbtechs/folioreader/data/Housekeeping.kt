package com.tbtechs.folioreader.data

import android.content.Context
import android.content.Intent
import android.util.Log
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore

private const val DAY = 24L * 60 * 60 * 1000

/** Keeps the app's storage from piling up. Runs once at start, away from the main thread. */
object Housekeeping {
    fun run(context: Context, library: Library) {
        // Working folders only ever hold files for a task that is over by now.
        File(context.cacheDir, "open").deleteRecursively()
        File(context.cacheDir, "tools").deleteRecursively()
        listOf("share", "camera").flatMap { File(context.cacheDir, it).listFiles()?.toList().orEmpty() }
            .filter { System.currentTimeMillis() - it.lastModified() > DAY }
            .forEach { it.deleteRecursively() }

        val marker = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (!marker.getBoolean("version2Ready", false)) {
            removeVersion1Data(context)
            importPermissions(context, library)
            marker.edit().putBoolean("version2Ready", true).apply()
        }
    }

    /**
     * The app before the rebuild kept a dictionary database, vocabulary, an API key store, OCR and translation
     * caches and a copy of the last PDF. None of it is used any more.
     */
    private fun removeVersion1Data(context: Context) {
        context.databaseList().forEach { context.deleteDatabase(it) }
        context.deleteSharedPreferences("lexiread_secure_prefs")
        File(context.applicationInfo.dataDir, "shared_prefs").listFiles()
            ?.filter { it.name.startsWith("com.google.") || it.name.startsWith("lexiread") }
            ?.forEach { it.delete() }
        File(context.filesDir, "datastore").deleteRecursively()
        context.filesDir.listFiles()
            ?.filter { it.name.startsWith("com.google.") }
            ?.forEach { it.deleteRecursively() }
        context.noBackupFilesDir.listFiles()?.forEach { it.deleteRecursively() }
        File(context.cacheDir, "ocr_cache").deleteRecursively()
        File(context.cacheDir, "current_pdf_cache.pdf").delete()
        try {
            val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (keys.containsAlias("_androidx_security_master_key_")) keys.deleteEntry("_androidx_security_master_key_")
        } catch (e: GeneralSecurityException) {
            Log.w("Folio", "Old key could not be removed", e)
        } catch (e: IOException) {
            Log.w("Folio", "Old key could not be removed", e)
        }
    }

    /** Files the old app still has permission to read show up in the new file list. */
    private fun importPermissions(context: Context, library: Library) {
        for (permission in context.contentResolver.persistedUriPermissions) {
            if (!permission.isReadPermission) continue
            val uri = permission.uri
            val (name, size) = describeFile(context, uri)
            if (size < 0) {
                context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                continue
            }
            library.opened(uri.toString(), name, size, "PDF", 0)
        }
    }
}
