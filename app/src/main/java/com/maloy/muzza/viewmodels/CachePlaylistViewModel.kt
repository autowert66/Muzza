package com.maloy.muzza.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.maloy.muzza.constants.HideExplicitKey
import com.maloy.muzza.constants.SongSortDescendingKey
import com.maloy.muzza.constants.SongSortType
import com.maloy.muzza.constants.SongSortTypeKey
import com.maloy.muzza.db.entities.Song
import com.maloy.muzza.extensions.reversed
import com.maloy.muzza.extensions.toEnum
import com.maloy.muzza.utils.CachedSongsRepository
import com.maloy.muzza.utils.dataStore
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class CachePlaylistViewModel @Inject constructor(
    private val cachedSongsRepository: CachedSongsRepository,
    @ApplicationContext context: Context
) : ViewModel() {
    /** Ids of fully cached, non-downloaded songs. */
    val cachedIds: StateFlow<Set<String>> = cachedSongsRepository.ids

    val cachedSongs: StateFlow<List<Song>?> = combine(
        context.dataStore.data
            .map { preferences ->
                Triple(
                    preferences[SongSortTypeKey].toEnum(SongSortType.CREATE_DATE),
                    preferences[SongSortDescendingKey] ?: true,
                    preferences[HideExplicitKey] ?: false
                )
            }
            .distinctUntilChanged(),
        cachedSongsRepository.songs
    ) { (sortType, descending, hideExplicit), songs ->
        songs?.let { all ->
            val visible = if (hideExplicit) all.filter { !it.song.explicit } else all
            when (sortType) {
                // The repository orders by last use, newest first.
                SongSortType.CREATE_DATE -> visible.reversed()

                SongSortType.NAME -> visible.sortedBy { it.song.title }

                SongSortType.ARTIST -> visible.sortedBy { song ->
                    song.artists.joinToString(separator = "") { it.name }
                }

                SongSortType.PLAY_TIME -> visible.sortedBy { it.song.totalPlayTime }
            }.reversed(descending)
        }
    }
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = null
        )

    fun removeSongFromCache(songId: String) {
        cachedSongsRepository.removeFromCache(songId)
    }

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing = _isRefreshing.asStateFlow()

    /** Recomputes the cached list now; the indicator is only a short acknowledgement of the pull. */
    fun refresh() {
        viewModelScope.launch {
            _isRefreshing.value = true
            try {
                cachedSongsRepository.refresh()
                delay(500)
            } finally {
                _isRefreshing.value = false
            }
        }
    }
}
