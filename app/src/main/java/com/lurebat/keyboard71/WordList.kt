package com.lurebat.keyboard71

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException

/**
 * The engine builds its search tree from `english.nbipack` once and then trusts it for good: it
 * checks the tree's own files, not the word list. After an update that brings another list, its four
 * check files go, so its next start builds the tree again and puts the learned words back on top.
 * Call before the engine starts.
 */
object WordList {
    private const val VERSION_ASSET = "wordlist-version.txt"
    private const val VERSION_FILE = "wordlist-version.txt"
    private val CHECK_FILES = listOf("sanity_post", "sanity_pre", "sanity_checksums", "sanity_precookedlang")

    fun refresh(context: Context) {
        try {
            val version = context.assets.open(VERSION_ASSET).use { it.readBytes().decodeToString().trim() }
            if (refresh(context.filesDir, version)) Log.i("Keyboard72", "word list $version: the engine will build its dictionary again")
        } catch (e: IOException) {
            Log.w("Keyboard72", "word list version", e)
        }
    }

    /** Whether the engine will build again. Learned words and settings are in other files and stay. */
    fun refresh(home: File, version: String): Boolean {
        val stamp = File(home, VERSION_FILE)
        if (stamp.isFile && stamp.readText().trim() == version) return false
        // If the app ends before the engine has built, the check files are still missing and it builds next time.
        val present = CHECK_FILES.map { File(home, it) }.filter { it.exists() }
        if (!present.all { it.delete() }) throw IOException("the engine's check files can't be deleted")
        stamp.writeText(version)
        return present.isNotEmpty()
    }
}
