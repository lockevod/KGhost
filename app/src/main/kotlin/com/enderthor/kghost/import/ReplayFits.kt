package com.enderthor.kghost.import_

import com.enderthor.kghost.extension.jsonForStorage
import com.enderthor.kghost.extension.jsonWithUnknownKeys
import com.enderthor.kghost.geo.atomicWriteText
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import timber.log.Timber

/**
 * Remembers which FitFiles were written for a Ride Replay session, so no import (a full rebuild included)
 * takes a replay for a ride.
 *
 * By FILE NAME, never by time: a replay can move the Karoo's clock to the replayed ride's date, so a time
 * window or a sourceKey could match the REAL ride instead. The Karoo writes a ride's FIT about a second
 * AFTER the ride ends, so the one file that appears between a replay and the next ride start is the replay's.
 */
class ReplayFits(tracksDir: File, private val fitFilesDir: File) {

    /** [before]: the FITs that existed during the replay whose own FIT hasn't been seen yet; null = none pending. */
    @Serializable
    private data class State(val ignored: Set<String> = emptySet(), val before: Set<String>? = null)

    private val file = File(tracksDir, FILE_NAME)

    /** The ride being recorded is a replay: from now on, the next new FIT is its own. */
    fun onReplayRide() = synchronized(LOCK) {
        // null = unreadable folder. Never treat that as "no files": the whole history would look new later.
        val names = fitNames() ?: return@synchronized
        save(settled(load()).copy(before = names))
    }

    /**
     * The replay's FIT is here or never will be (discarded ride), so decide now and stop waiting: a claim left
     * open would take the next file that appears, and that can be a real ride. Called shortly after the replay
     * ends and again at every ride start, when the new ride's FIT doesn't exist yet.
     */
    fun closeClaim() = synchronized(LOCK) {
        val state = load()
        if (state.before != null) save(settled(state).copy(before = null))
    }

    /** Names of the FitFiles an import must skip. */
    fun ignored(): Set<String> = synchronized(LOCK) {
        val state = load()
        settled(state).also { if (it != state) save(it) }.ignored
    }

    private fun settled(state: State): State {
        val before = state.before ?: return state
        // A ride leaves exactly one FIT. Several new ones (files copied by hand) are ambiguous: importing a
        // replay is a nuisance, hiding a real ride is a loss.
        val replay = (fitNames().orEmpty() - before).singleOrNull() ?: return state
        Timber.i("KVP replay: found the replay's FIT; imports will skip it")
        return State(ignored = state.ignored + replay)
    }

    private fun fitNames(): Set<String>? =
        fitFilesDir.list()?.filter { it.endsWith(".fit", ignoreCase = true) }?.toSet()

    private fun load(): State =
        if (!file.isFile) State()
        else runCatching { jsonWithUnknownKeys.decodeFromString<State>(file.readText()) }
            // The exception quotes the file, FIT names included: log only its type.
            .getOrElse { Timber.w("%s unreadable (%s); starting empty", FILE_NAME, it.javaClass.simpleName); State() }

    private fun save(state: State) {
        if (!atomicWriteText(file, jsonForStorage.encodeToString(state))) Timber.w("could not persist %s", FILE_NAME)
    }

    companion object {
        const val FILE_NAME = "replay-fits.json"
        // The extension and the import runner each build their own instance over the same file.
        private val LOCK = Any()
    }
}
