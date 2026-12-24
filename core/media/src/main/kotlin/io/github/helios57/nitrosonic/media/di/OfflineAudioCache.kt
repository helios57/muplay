package io.github.helios57.nitrosonic.media.di

import javax.inject.Qualifier

/**
 * The cache that holds the audio of saved playlists and often-played songs, as opposed to the
 * unqualified streaming cache.
 *
 * Two caches because they are two promises. The streaming cache is a bounded LRU in `cacheDir`
 * that the system may empty at will; a song that is kept must survive both its eviction and the
 * system's, so it lives in `filesDir` with no evictor at all and leaves only when `OfflineDownloads`
 * finds that nothing wants it any more.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class OfflineAudioCache
