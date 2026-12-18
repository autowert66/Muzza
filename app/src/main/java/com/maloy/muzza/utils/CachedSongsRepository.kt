package com.maloy.muzza.utils

import androidx.media3.common.C
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.SimpleCache
import com.maloy.muzza.db.MusicDatabase
import com.maloy.muzza.db.SQLITE_MAX_VARIABLES
import com.maloy.muzza.db.entities.Song
import com.maloy.muzza.di.DownloadCache
import com.maloy.muzza.di.PlayerCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Single source of truth for "cached songs": songs whose audio is fully present in the player
 * cache and that are not downloaded. The set is derived live from the cache keys (nothing is
 * persisted in the database) and recomputed on [CacheWatcher] ticks and after explicit
 * [refresh]/[removeFromCache] calls. Both flows are shared and only active, off the main thread,
 * while at least one collector is subscribed.
 *
 * [ids] is computed from the caches alone, because it is observed by every song list item;
 * only [songs] touches the database.
 */
@Singleton
class CachedSongsRepository @Inject constructor(
    private val database: MusicDatabase,
    cacheWatcher: CacheWatcher,
    @PlayerCache private val playerCache: SimpleCache,
    @DownloadCache private val downloadCache: SimpleCache,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val refreshRequests = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    private val triggers = merge(cacheWatcher.ticks, refreshRequests)

    /** Ids of fully cached, non-downloaded songs, for cheap membership checks from list items and menus. */
    val ids: StateFlow<Set<String>> = triggers
        .map { computeCachedIds() }
        .distinctUntilChanged()
        .flowOn(Dispatchers.IO)
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /** Fully cached, non-downloaded songs, most recently used first. Null until first computed. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val songs: StateFlow<List<Song>?> = triggers
        .mapLatest { computeCachedSongs() }
        .flowOn(Dispatchers.IO)
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    /** Recomputes the list now instead of waiting for the next tick. */
    fun refresh() {
        refreshRequests.tryEmit(Unit)
    }

    /** Drops the song from the player cache; the file work runs off the calling thread. */
    fun removeFromCache(songId: String) {
        scope.launch(Dispatchers.IO) {
            playerCache.removeResource(songId)
            refresh()
        }
    }

    /** Keys whose full content length is in the player cache and that are not downloaded. */
    private fun computeCachedIds(): Set<String> {
        val downloaded = downloadCache.keys.toSet()
        return playerCache.keys.filterTo(HashSet()) { key ->
            key !in downloaded && isFullyCached(key)
        }
    }

    private fun isFullyCached(key: String): Boolean {
        val contentLength = ContentMetadata.getContentLength(playerCache.getContentMetadata(key))
        return contentLength != C.LENGTH_UNSET.toLong() && playerCache.isCached(key, 0, contentLength)
    }

    private suspend fun computeCachedSongs(): List<Song> = withContext(Dispatchers.IO) {
        val cachedIds = computeCachedIds()
        if (cachedIds.isEmpty()) return@withContext emptyList()

        cachedIds.toList()
            .chunked(SQLITE_MAX_VARIABLES)
            .flatMap { database.getSongsByIds(it) }
            .sortedByDescending { song ->
                playerCache.getCachedSpans(song.song.id).maxOfOrNull { it.lastTouchTimestamp } ?: 0L
            }
    }
}
