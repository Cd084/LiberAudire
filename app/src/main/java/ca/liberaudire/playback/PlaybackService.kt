package ca.liberaudire.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import ca.liberaudire.App
import ca.liberaudire.Graph
import ca.liberaudire.MainActivity
import ca.liberaudire.data.Progress
import ca.liberaudire.plex.Book
import ca.liberaudire.plex.BookDetail
import ca.liberaudire.plexPartUri
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * Plays books in the background, with the lock-screen/notification controls,
 * Bluetooth buttons and Android Auto all talking to it.
 *
 * Media items: "book:<key>" (a whole book; expanded into its files and the
 * resume position when played), "author:<key>" and the browse folders below.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {
    private lateinit var g: Graph
    private lateinit var exo: ExoPlayer
    private lateinit var player: BookPlayer
    private lateinit var session: MediaLibrarySession
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var ticker: Job? = null
    private var retries = 0

    override fun onCreate() {
        super.onCreate()
        g = App.graph(this)
        exo = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(g.cacheDataSourceFactory))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true) // pause when headphones/car disconnect
            .setWakeMode(C.WAKE_MODE_NETWORK)  // keep CPU + Wi-Fi awake while playing
            // Read ~10 minutes ahead. It goes through the cache, so those
            // minutes are on the phone and survive losing signal.
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(5 * 60_000, 12 * 60_000, 2_500, 5_000)
                    .setTargetBufferBytes(64 * 1024 * 1024)
                    .setPrioritizeTimeOverSizeThresholds(true)
                    .build()
            )
            .build()
        player = BookPlayer(exo, g)
        exo.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) { retries = 0; startTicker() } else saveProgress(sync = true, state = "paused")
            }

            /**
             * Lost the connection mid-book (a dead zone longer than the ~10
             * minutes cached ahead, or a change of network): pick an address
             * again and carry on by itself, a few times with growing waits.
             */
            override fun onPlayerError(error: PlaybackException) {
                if (error.errorCode !in 2000..2999) return // only network/file-reading errors
                g.server.value?.invalidate()
                if (!exo.playWhenReady || retries >= RETRY_WAITS_S.size) return
                val wait = RETRY_WAITS_S[retries++] * 1000L
                scope.launch {
                    delay(wait)
                    if (exo.playerError != null && exo.playWhenReady) exo.prepare()
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) markPreviousFileFinished()
                saveProgress(sync = true, state = if (exo.isPlaying) "playing" else "paused")
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) bookFinished()
            }

            override fun onPlaybackParametersChanged(params: PlaybackParameters) {
                val key = player.book?.book?.key ?: return
                g.saveProgress(key) { (it ?: Progress(0, 0, System.currentTimeMillis())).copy(speed = params.speed) }
            }
        })
        session = MediaLibrarySession.Builder(this, player, Callback())
            .setSessionActivity(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            )
            .setMediaButtonPreferences(skipButtons())
            .build()
    }

    /** -30/+30 (or the amounts set in Settings) on the notification, lock screen and car. */
    private fun skipButtons(): List<CommandButton> = listOf(
        CommandButton.Builder(
            if (g.prefs.skipBackSec == 30) CommandButton.ICON_SKIP_BACK_30
            else if (g.prefs.skipBackSec == 15) CommandButton.ICON_SKIP_BACK_15
            else if (g.prefs.skipBackSec == 10) CommandButton.ICON_SKIP_BACK_10 else CommandButton.ICON_SKIP_BACK
        ).setPlayerCommand(Player.COMMAND_SEEK_BACK).setSlots(CommandButton.SLOT_BACK)
            .setDisplayName("Back ${g.prefs.skipBackSec} seconds").build(),
        CommandButton.Builder(
            if (g.prefs.skipForwardSec == 30) CommandButton.ICON_SKIP_FORWARD_30
            else if (g.prefs.skipForwardSec == 15) CommandButton.ICON_SKIP_FORWARD_15
            else if (g.prefs.skipForwardSec == 10) CommandButton.ICON_SKIP_FORWARD_10 else CommandButton.ICON_SKIP_FORWARD
        ).setPlayerCommand(Player.COMMAND_SEEK_FORWARD).setSlots(CommandButton.SLOT_FORWARD)
            .setDisplayName("Forward ${g.prefs.skipForwardSec} seconds").build(),
    )

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiping the app away while paused stops the service; while playing it carries on.
        if (!exo.playWhenReady || exo.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        saveProgress(sync = true, state = "stopped")
        session.release()
        exo.release()
        scope.cancel()
        super.onDestroy()
    }

    // ------------------------------------------------------------ progress

    private var lastTick = 0L
    private var ticks = 0

    private fun startTicker() {
        ticker?.cancel()
        lastTick = System.currentTimeMillis()
        ticker = scope.launch {
            while (isActive) {
                delay(15_000)
                if (!exo.isPlaying) break
                // Locally every 15 s; to Plex every 30 s.
                saveProgress(sync = ++ticks % 2 == 0, state = "playing")
            }
        }
    }

    private fun saveProgress(sync: Boolean, state: String) {
        val detail = player.book ?: return
        val key = detail.book.key
        val now = System.currentTimeMillis()
        val listened = if (lastTick > 0 && (exo.isPlaying || state == "paused")) (now - lastTick).coerceIn(0, 60_000) else 0
        lastTick = if (exo.isPlaying) now else 0
        val idx = exo.currentMediaItemIndex
        val pos = exo.currentPosition
        g.saveProgress(key) { old ->
            Progress(
                trackIndex = idx, positionMs = pos, updatedAt = now, synced = false,
                finished = false, listenedMs = (old?.listenedMs ?: 0) + listened,
                speed = exo.playbackParameters.speed,
            )
        }
        maybeDownloadWholeBook(detail)
        if (sync) {
            val track = detail.tracks.getOrNull(idx) ?: return
            val server = g.server.value ?: return
            g.scope.launch {
                runCatching { server.reportTimeline(track, state, pos) }.onSuccess {
                    g.store.progress(key)?.let { p ->
                        if (p.trackIndex == idx && p.positionMs == pos) g.store.setProgress(key, p.copy(synced = true))
                    }
                }
            }
        }
    }

    /** After N minutes (Settings, default 10) of a book, download all of it. */
    private fun maybeDownloadWholeBook(detail: BookDetail) {
        val min = g.prefs.autoDownloadAfterMin
        if (min <= 0) return
        val p = g.store.progress(detail.book.key) ?: return
        if (p.listenedMs >= min * 60_000L && detail.book.key !in g.store.downloads.value) {
            g.downloads.downloadBook(detail, pinned = false)
        }
    }

    private fun markPreviousFileFinished() {
        val detail = player.book ?: return
        val prev = detail.tracks.getOrNull(exo.currentMediaItemIndex - 1) ?: return
        val server = g.server.value ?: return
        g.scope.launch { runCatching { server.reportTimeline(prev, "stopped", prev.durationMs) } }
    }

    private fun bookFinished() {
        val detail = player.book ?: return
        val last = detail.tracks.lastOrNull() ?: return
        g.saveProgress(detail.book.key) {
            (it ?: Progress(0, 0, 0)).copy(
                trackIndex = detail.tracks.lastIndex, positionMs = last.durationMs,
                updatedAt = System.currentTimeMillis(), synced = false, finished = true,
            )
        }
        g.server.value?.let { s -> g.scope.launch { runCatching { s.reportTimeline(last, "stopped", last.durationMs) } } }
        g.downloads.onBookFinished(detail.book.key)
    }

    // ------------------------------------------------------------ media items

    private suspend fun loadBook(key: String): BookDetail? {
        val fresh = g.server.value?.let { s -> runCatching { s.book(key) }.getOrNull() }
        if (fresh != null) g.store.saveBook(fresh)
        return fresh ?: g.store.book(key)
    }

    private fun bookItem(b: Book): MediaItem = MediaItem.Builder()
        .setMediaId("book:${b.key}")
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(b.title)
                .setArtist(b.author)
                .setArtworkUri(g.art.uri(b.thumb, 400))
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK)
                .build()
        ).build()

    private fun folder(id: String, title: String) = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setIsBrowsable(true).setIsPlayable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS).build()
        ).build()

    private fun trackItems(detail: BookDetail): List<MediaItem> {
        val art = g.art.uri(detail.book.thumb, 600)
        return detail.tracks.mapIndexed { i, t ->
            MediaItem.Builder()
                .setMediaId("track:${detail.book.key}:$i")
                .setUri(plexPartUri(t.partKey))
                .setCustomCacheKey(cacheKey(t.partKey))
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(if (detail.tracks.size > 1) detail.chapterTitle(i) else detail.book.title)
                        .setArtist(detail.book.author)
                        .setAlbumTitle(detail.book.title)
                        .setAlbumArtist(detail.book.author)
                        .setArtworkUri(art)
                        .setTrackNumber(i + 1)
                        .setTotalTrackCount(detail.tracks.size)
                        .setDurationMs(t.durationMs)
                        .setIsBrowsable(false)
                        .setIsPlayable(true)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER)
                        .build()
                ).build()
        }
    }

    private fun serverName() = g.server.value?.info?.name ?: "your Plex server"

    /** Tells the car / phone why something didn't work (shown as a message), then fails. */
    private fun fail(message: String): Nothing {
        session.sendError(SessionError(SessionError.ERROR_IO, message))
        throw IOException(message)
    }

    /** A book as files + where to resume, ready for the player. */
    private suspend fun prepare(bookKey: String): MediaSession.MediaItemsWithStartPosition {
        val detail = loadBook(bookKey)
            ?: fail("Can't reach ${serverName()}, and this book isn't saved on the phone yet.")
        if (detail.tracks.isEmpty()) fail("This book has no audio files.")
        val authorChanged = player.book?.book?.authorKey != detail.book.authorKey
        player.book = detail
        if (authorChanged) session.notifyChildrenChanged("root", 6, null) // "More by …" follows the book
        val (i, pos) = g.resumePosition(detail)
        val speed = g.store.progress(bookKey)?.speed ?: g.prefs.defaultSpeed
        exo.setPlaybackSpeed(speed)
        g.downloads.trimStreamingCache(keepBook = bookKey)
        return MediaSession.MediaItemsWithStartPosition(trackItems(detail), i, pos)
    }

    private suspend fun continueListening(): List<Book> {
        val local = g.store.progress.value.entries
            .filter { !it.value.finished }
            .sortedByDescending { it.value.updatedAt }
            .mapNotNull { g.store.book(it.key)?.book }
        val section = g.prefs.libraryKey
        val remote = section?.let { s -> g.server.value?.let { runCatching { it.recentlyPlayed(s) }.getOrNull() } }
        return (local + (remote ?: emptyList())).distinctBy { it.key }.take(30)
    }

    /** The book in the player, or else the last one listened to. */
    private fun currentBook(): Book? = player.book?.book
        ?: g.store.progress.value.maxByOrNull { it.value.updatedAt }?.key?.let { g.store.book(it)?.book }

    private val searchResults = java.util.concurrent.ConcurrentHashMap<String, List<MediaItem>>()

    private suspend fun search(query: String): List<Book> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        if (searchResults.size > 20) searchResults.clear()
        val remote = g.prefs.libraryKey?.let { sec -> g.server.value?.let { runCatching { it.search(sec, q) }.getOrNull() } }
        return remote ?: savedBooks().filter { it.title.contains(q, true) || it.author.contains(q, true) }
    }

    /** Every book the phone has a saved copy of, for searching without Plex. */
    private fun savedBooks(): List<Book> =
        (g.store.downloads.value.keys.mapNotNull { g.store.book(it)?.book } +
            g.store.list("continue") + g.store.list("recent") + g.store.list("all")).distinctBy { it.key }

    /**
     * Which book a play request means: a "book:<key>" item, or, from the
     * Assistant ("play The Hobbit on LiberAudīre"), what was said; nothing
     * said means carry on with the last book.
     */
    private suspend fun bookKeyFor(item: MediaItem?): String? {
        item ?: return null
        if (item.mediaId.startsWith("book:")) return item.mediaId.removePrefix("book:")
        if (item.mediaId.isNotEmpty()) return null
        val spoken = item.requestMetadata.searchQuery?.trim()
        if (spoken.isNullOrEmpty()) {
            return g.store.progress.value.entries.filter { !it.value.finished }.maxByOrNull { it.value.updatedAt }?.key
        }
        return search(spoken).firstOrNull()?.key ?: fail("Couldn't find \"$spoken\"")
    }

    private fun page(items: List<MediaItem>, page: Int, pageSize: Int): ImmutableList<MediaItem> {
        val from = (page.toLong() * pageSize).coerceIn(0, items.size.toLong()).toInt()
        val to = from + minOf(pageSize, items.size - from)
        return ImmutableList.copyOf(items.subList(from, to))
    }

    private inner class Callback : MediaLibrarySession.Callback {
        override fun onGetLibraryRoot(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            com.google.common.util.concurrent.Futures.immediateFuture(LibraryResult.ofItem(folder("root", "LiberAudīre"), params))

        override fun onGetChildren(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String,
            page: Int, pageSize: Int, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
            val section = g.prefs.libraryKey
            val s = g.server.value
            // Every list falls back to the last copy seen, so the car still has
            // something to show (and play from downloads) when Plex can't be reached.
            val items: List<MediaItem> = when {
                parentId == "root" -> listOfNotNull(
                    // Finished a book? Its author's other books are one tap away while driving.
                    currentBook()?.takeIf { it.authorKey != null }?.let { folder("byauthor:${it.authorKey}", "More by ${it.author}") },
                    folder("continue", "Continue listening"),
                    folder("downloads", "Downloaded"),
                    folder("recent", "Recently added"),
                    folder("authors", "Authors"),
                )
                parentId.startsWith("byauthor:") -> {
                    val key = parentId.removePrefix("byauthor:")
                    val books = s?.let { runCatching { it.booksBy(key) }.getOrNull() }
                    val list = books?.also { g.store.saveList("author-$key", it) } ?: g.store.list("author-$key")
                    // Unfinished ones first, so "what's next" is at the top.
                    list.sortedBy { g.store.progress(it.key)?.finished == true }.map(::bookItem)
                }
                parentId == "continue" -> continueListening().map(::bookItem)
                parentId == "downloads" -> g.store.downloads.value.keys.mapNotNull { g.store.book(it)?.book }.map(::bookItem)
                parentId == "recent" -> {
                    val books = section?.let { sec -> s?.let { runCatching { it.recentlyAdded(sec) }.getOrNull() } }
                    (books?.also { g.store.saveList("recent", it) } ?: g.store.list("recent")).map(::bookItem)
                }
                parentId == "authors" -> {
                    val authors = section?.let { sec -> s?.let { runCatching { it.authors(sec) }.getOrNull() } }
                    (authors?.also { g.store.saveAuthors(it) } ?: g.store.authors()).map { folder("author:${it.ratingKey}", it.title) }
                }
                parentId.startsWith("author:") -> {
                    val key = parentId.removePrefix("author:")
                    val books = s?.let { runCatching { it.booksBy(key) }.getOrNull() }
                    (books?.also { g.store.saveList("author-$key", it) } ?: g.store.list("author-$key")).map(::bookItem)
                }
                else -> emptyList()
            }
            if (items.isEmpty() && parentId != "downloads" && s?.baseUrl == null) {
                val error = SessionError(SessionError.ERROR_IO, "Can't reach ${serverName()}")
                return@future if (params != null) LibraryResult.ofError(error, params) else LibraryResult.ofError(error)
            }
            LibraryResult.ofItemList(page(items, page, pageSize), params)
        }

        /** Search from the car (typed or spoken). Falls back to saved lists when Plex can't be reached. */
        override fun onSearch(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> = scope.future {
            val results = search(query).map(::bookItem)
            searchResults[query] = results
            session.notifySearchResultChanged(browser, query, results.size, params)
            LibraryResult.ofVoid()
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String,
            page: Int, pageSize: Int, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
            val results = searchResults[query] ?: search(query).map(::bookItem).also { searchResults[query] = it }
            LibraryResult.ofItemList(page(results, page, pageSize), params)
        }

        override fun onGetItem(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = scope.future {
            val book = mediaId.removePrefix("book:").let { g.store.book(it)?.book ?: loadBook(it)?.book }
            if (book != null) LibraryResult.ofItem(bookItem(book), null) else LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
        }

        /** Playing a "book:<key>" item plays the whole book from where you left off. */
        override fun onSetMediaItems(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>,
            startIndex: Int, startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            val bookKey = bookKeyFor(mediaItems.firstOrNull())
            bookKey?.let { prepare(it) }
                ?: MediaSession.MediaItemsWithStartPosition(mediaItems, startIndex, startPositionMs)
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = scope.future {
            bookKeyFor(mediaItems.firstOrNull())?.let { prepare(it).mediaItems.toMutableList() } ?: mediaItems
        }

        /** "Resume" from Bluetooth, the car or the system media controls: the last book played. */
        override fun onPlaybackResumption(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            val last = g.store.progress.value.entries.filter { !it.value.finished }.maxByOrNull { it.value.updatedAt }?.key
            last?.let { prepare(it) } ?: throw UnsupportedOperationException("Nothing to resume")
        }
    }

    companion object {
        private val RETRY_WAITS_S = listOf(3, 10, 20, 30, 60)

        /** What the app hands the player to play a whole book from where you left off. */
        fun bookMediaItem(key: String): MediaItem = MediaItem.Builder().setMediaId("book:$key").build()
    }
}
