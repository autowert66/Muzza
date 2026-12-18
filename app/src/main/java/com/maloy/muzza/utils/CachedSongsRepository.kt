package com.maloy.muzza.utils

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
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Single source of truth for "cached songs": songs whose audio is fully present in the player
 * cache and that are not downloaded. The list is derived live from the cache keys (nothing is
 * persisted in the database) and recomputed on [CacheWatcher] ticks and after explicit
 * [refresh]/[removeFromCache] calls. Both flows are shared and only active, off the main thread,
 * while at least one collector is subscribed.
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

    /** Fully cached, non-downloaded songs, most recently used first. Null until first computed. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val songs: StateFlow<List<Song>?> = merge(cacheWatcher.ticks, refreshRequests)
        .mapLatest { computeCachedSongs() }
        .flowOn(Dispatchers.IO)
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    /** Ids of [songs], for cheap membership checks from list items and menus. */
    val ids: StateFlow<Set<String>> = songs
        .map { list -> list?.mapTo(HashSet()) { it.song.id } ?: emptySet() }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /** Recomputes the list now instead of waiting for the next tick. */
    fun refresh() {
        refreshRequests.tryEmit(Unit)
    }

    fun removeFromCache(songId: String) {
        playerCache.removeResource(songId)
        refresh()
    }

    private suspend fun computeCachedSongs(): List<Song> = withContext(Dispatchers.IO) {
        val pureCacheIds = playerCache.keys.toSet().subtract(downloadCache.keys.toSet())
        if (pureCacheIds.isEmpty()) return@withContext emptyList()

        pureCacheIds.toList()
            .chunked(SQLITE_MAX_VARIABLES)
            .flatMap { database.getSongsByIds(it) }
            .filter {
                val contentLength = it.format?.contentLength
                contentLength != null && playerCache.isCached(it.song.id, 0, contentLength)
            }
            .sortedByDescending { song ->
                playerCache.getCachedSpans(song.song.id).maxOfOrNull { it.lastTouchTimestamp } ?: 0L
            }
    }
}
