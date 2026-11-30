package app.solco.music.service

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.Settings
import android.service.notification.NotificationListenerService
import app.solco.music.data.local.ChunkEntity
import app.solco.music.data.local.NameEntity
import app.solco.music.data.local.OutboxEntity
import app.solco.music.data.local.SolcoDatabase
import app.solco.music.data.model.NowPlaying
import app.solco.music.domain.TextNormalizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class ScrobbleNotificationEvent(
    val uts: Long,
    val artist: String,
    val track: String,
    val album: String,
    val packageName: String
)

data class DetectedMediaApp(
    val packageName: String,
    val label: String,
    val enabled: Boolean
)

/**
 * In-process reactive bus connecting SolcoMediaListenerService with SolcoRepository/UI.
 */
object LocalScrobbleBus {
    private val _nowPlaying = MutableStateFlow<NowPlaying?>(null)
    val nowPlaying: StateFlow<NowPlaying?> = _nowPlaying.asStateFlow()

    private val _lastDetectedApp = MutableStateFlow<String?>(null)
    val lastDetectedApp: StateFlow<String?> = _lastDetectedApp.asStateFlow()

    private val _scrobbles = MutableSharedFlow<ScrobbleNotificationEvent>(extraBufferCapacity = 32)
    val scrobbles: SharedFlow<ScrobbleNotificationEvent> = _scrobbles.asSharedFlow()

    fun publishNowPlaying(np: NowPlaying?, pkg: String?) {
        _nowPlaying.value = np
        if (pkg != null) _lastDetectedApp.value = pkg
    }

    fun emitScrobble(ev: ScrobbleNotificationEvent) {
        _scrobbles.tryEmit(ev)
    }
}

object ScrobblerPrefs {
    private const val PREF_NAME = "solco_direct_scrobbler"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_SEEN_PKGS = "seen_pkgs"
    private const val KEY_DISABLED_PKGS = "disabled_pkgs"
    private const val KEY_ALLOWED_PKGS = "allowed_pkgs"

    // Non-music apps ignored by default unless user explicitly enables them
    private val DEFAULT_IGNORED_FRAGMENTS = listOf(
        "whatsapp", "telegram", "instagram", "tiktok", "musically", "facebook", "snapchat",
        "twitter", "reddit", "netflix", "primevideo", "disney", "twitch", "chrome", "firefox",
        "brave", "opera", "edge", "dialer", "telecom", "incallui", "gallery", "photos", "camera",
        "podcast", "audible"
    )

    // Known music players enabled automatically by default
    private val KNOWN_MUSIC_FRAGMENTS = listOf(
        "spotify", "spotishit", "obelisk", "music", "deezer", "tidal", "soundcloud", "apple",
        "bandcamp", "poweramp", "symfonium", "plexamp", "musicolet", "aimp", "blackplayer",
        "pulsar", "retro", "metrolist", "innertune", "outertune", "rimusic", "vimusic", "simpmusic",
        "ytm", "revanced", "xmanager", "echo"
    )

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun hasNotificationListenerPermission(ctx: Context): Boolean {
        val enabled = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
        return enabled.contains(ctx.packageName)
    }

    fun isEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_ENABLED, true)

    fun setEnabled(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun recordSeenPackage(ctx: Context, pkg: String) {
        if (pkg.isBlank() || pkg == ctx.packageName) return
        val p = prefs(ctx)
        val cur = p.getStringSet(KEY_SEEN_PKGS, emptySet()).orEmpty().toMutableSet()
        if (cur.add(pkg)) {
            p.edit().putStringSet(KEY_SEEN_PKGS, cur).apply()
        }
    }

    fun isPackageAllowed(ctx: Context, pkg: String): Boolean {
        if (pkg.isBlank() || pkg == ctx.packageName) return false
        val p = prefs(ctx)
        val disabled = p.getStringSet(KEY_DISABLED_PKGS, emptySet()).orEmpty()
        if (pkg in disabled) return false
        val allowed = p.getStringSet(KEY_ALLOWED_PKGS, emptySet()).orEmpty()
        if (pkg in allowed) return true
        val lower = pkg.lowercase()
        // If it's a known music app (Spotify, Spotishit, YouTube Music, etc.), allow automatically!
        if (KNOWN_MUSIC_FRAGMENTS.any { lower.contains(it) }) return true
        // Ignore obvious non-music apps (social/video/browsers) unless explicitly enabled by user
        if (DEFAULT_IGNORED_FRAGMENTS.any { lower.contains(it) }) return false
        // Allow other unknown dedicated media apps by default so custom Spotify clients work out-of-the-box!
        return true
    }

    fun setPackageAllowed(ctx: Context, pkg: String, allow: Boolean) {
        val p = prefs(ctx)
        val disabled = p.getStringSet(KEY_DISABLED_PKGS, emptySet()).orEmpty().toMutableSet()
        val allowed = p.getStringSet(KEY_ALLOWED_PKGS, emptySet()).orEmpty().toMutableSet()
        if (allow) {
            disabled.remove(pkg)
            allowed.add(pkg)
        } else {
            allowed.remove(pkg)
            disabled.add(pkg)
        }
        p.edit()
            .putStringSet(KEY_DISABLED_PKGS, disabled)
            .putStringSet(KEY_ALLOWED_PKGS, allowed)
            .apply()
    }

    fun getDetectedApps(ctx: Context): List<DetectedMediaApp> {
        val pm = ctx.packageManager
        val seen = prefs(ctx).getStringSet(KEY_SEEN_PKGS, emptySet()).orEmpty()
        return seen.map { pkg ->
            val label = runCatching {
                val info = pm.getApplicationInfo(pkg, 0)
                pm.getApplicationLabel(info).toString()
            }.getOrDefault(pkg)
            DetectedMediaApp(pkg, label, isPackageAllowed(ctx, pkg))
        }.sortedWith(compareByDescending<DetectedMediaApp> { it.enabled }.thenBy { it.label.lowercase() })
    }
}

/**
 * Direct Android MediaSession listener service.
 * Tracks plays from ANY music app on the device (including Spotishit, Spotify, YouTube Music, etc.)
 * directly into Solco's Room DB and Firestore outbox — zero external scrobbler app required!
 */
class SolcoMediaListenerService : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private var mediaSessionManager: MediaSessionManager? = null
    private val activeCallbacks = LinkedHashMap<MediaController, MediaController.Callback>()

    private data class TrackSession(
        val pkg: String,
        val artist: String,
        val track: String,
        val album: String,
        val durationMs: Long,
        val artUri: String?,
        val startedUts: Long,
        var accumulatedPlayMs: Long = 0L,
        var playResumedAtMs: Long? = null,
        var scrobbled: Boolean = false
    ) {
        fun key(): String = "${pkg.lowercase()}|${TextNormalizer.norm(artist)}|${TextNormalizer.norm(track)}"
    }

    @Volatile
    private var currentSession: TrackSession? = null
    private var timerJob: Job? = null

    private val sessionsChangedListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        syncControllers(controllers.orEmpty())
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        attachMediaSessionManager()
    }

    override fun onCreate() {
        super.onCreate()
        attachMediaSessionManager()
    }

    override fun onDestroy() {
        detachAll()
        scope.cancel()
        super.onDestroy()
    }

    private fun attachMediaSessionManager() {
        runCatching {
            val mgr = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return
            mediaSessionManager = mgr
            val cn = ComponentName(this, SolcoMediaListenerService::class.java)
            runCatching { mgr.removeOnActiveSessionsChangedListener(sessionsChangedListener) }
            mgr.addOnActiveSessionsChangedListener(sessionsChangedListener, cn)
            syncControllers(mgr.getActiveSessions(cn))
        }
    }

    private fun detachAll() {
        timerJob?.cancel()
        runCatching { mediaSessionManager?.removeOnActiveSessionsChangedListener(sessionsChangedListener) }
        for ((ctrl, cb) in activeCallbacks) {
            runCatching { ctrl.unregisterCallback(cb) }
        }
        activeCallbacks.clear()
    }

    @Synchronized
    private fun syncControllers(controllers: List<MediaController>) {
        // Remove stale controllers
        val currentTokens = controllers.map { it.sessionToken }.toSet()
        val toRemove = activeCallbacks.keys.filter { it.sessionToken !in currentTokens }
        for (c in toRemove) {
            activeCallbacks.remove(c)?.let { runCatching { c.unregisterCallback(it) } }
        }

        // Attach new controllers
        for (ctrl in controllers) {
            if (activeCallbacks.keys.any { it.sessionToken == ctrl.sessionToken }) continue
            val cb = object : MediaController.Callback() {
                override fun onMetadataChanged(metadata: MediaMetadata?) {
                    handleControllerUpdate(ctrl)
                }

                override fun onPlaybackStateChanged(state: PlaybackState?) {
                    handleControllerUpdate(ctrl)
                }
            }
            ctrl.registerCallback(cb)
            activeCallbacks[ctrl] = cb
            handleControllerUpdate(ctrl)
        }
    }

    @Synchronized
    private fun handleControllerUpdate(ctrl: MediaController) {
        val pkg = ctrl.packageName.orEmpty()
        if (pkg.isBlank() || pkg == packageName) return
        ScrobblerPrefs.recordSeenPackage(this, pkg)
        if (!ScrobblerPrefs.isEnabled(this) || !ScrobblerPrefs.isPackageAllowed(this, pkg)) return

        val meta = ctrl.metadata
        val pb = ctrl.playbackState
        val isPlaying = pb?.state == PlaybackState.STATE_PLAYING

        val track = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: ""
        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
            ?: ""
        val album = meta?.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty()
        val durMs = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L
        val artUri = meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_ART_URI)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)

        if (track.isBlank() || artist.isBlank()) {
            if (!isPlaying && currentSession?.pkg == pkg) {
                pauseCurrentSession()
            }
            return
        }

        val nowMs = System.currentTimeMillis()
        val nowSec = nowMs / 1000L
        val newKey = "${pkg.lowercase()}|${TextNormalizer.norm(artist)}|${TextNormalizer.norm(track)}"
        val prev = currentSession

        if (prev != null && prev.key() == newKey) {
            // Same track: check if user restarted it (repeat) after it was already scrobbled
            val posMs = pb?.position ?: -1L
            if (prev.scrobbled && isPlaying && posMs in 0L..5_000L && prev.accumulatedPlayMs > 25_000L) {
                // New play of same track on repeat!
                currentSession = TrackSession(
                    pkg = pkg, artist = artist.trim(), track = track.trim(), album = album.trim(),
                    durationMs = durMs, artUri = artUri, startedUts = nowSec,
                    accumulatedPlayMs = 0L, playResumedAtMs = nowMs, scrobbled = false
                )
                scheduleScrobbleTimer()
            } else if (isPlaying) {
                if (prev.playResumedAtMs == null) prev.playResumedAtMs = nowMs
                LocalScrobbleBus.publishNowPlaying(
                    NowPlaying(prev.artist, prev.track, prev.album, prev.artUri, nowMs),
                    pkg
                )
                if (!prev.scrobbled) scheduleScrobbleTimer()
            } else {
                pauseCurrentSession()
            }
            return
        }

        // Different track started — finalize previous if it already crossed threshold
        if (prev != null) {
            flushAccumulated(prev, nowMs)
            checkAndCommitScrobble(prev)
        }

        if (isPlaying) {
            currentSession = TrackSession(
                pkg = pkg,
                artist = artist.trim(),
                track = track.trim(),
                album = album.trim(),
                durationMs = durMs,
                artUri = artUri,
                startedUts = nowSec,
                accumulatedPlayMs = 0L,
                playResumedAtMs = nowMs,
                scrobbled = false
            )
            LocalScrobbleBus.publishNowPlaying(
                NowPlaying(artist.trim(), track.trim(), album.trim(), artUri, nowMs),
                pkg
            )
            scheduleScrobbleTimer()
        } else if (prev?.pkg == pkg) {
            currentSession = null
            LocalScrobbleBus.publishNowPlaying(null, null)
        }
    }

    private fun pauseCurrentSession() {
        val cur = currentSession ?: return
        val nowMs = System.currentTimeMillis()
        flushAccumulated(cur, nowMs)
        checkAndCommitScrobble(cur)
        timerJob?.cancel()
        LocalScrobbleBus.publishNowPlaying(null, null)
    }

    private fun flushAccumulated(session: TrackSession, nowMs: Long) {
        val resumedAt = session.playResumedAtMs ?: return
        val delta = (nowMs - resumedAt).coerceAtLeast(0L)
        session.accumulatedPlayMs += delta
        session.playResumedAtMs = null
    }

    private fun thresholdFor(session: TrackSession): Long {
        return when {
            session.durationMs in 10_000L..60_000L -> (session.durationMs / 2L).coerceAtLeast(15_000L)
            else -> 30_000L
        }
    }

    private fun scheduleScrobbleTimer() {
        timerJob?.cancel()
        val snap = currentSession ?: return
        if (snap.scrobbled) return
        val threshold = thresholdFor(snap)
        val already = snap.accumulatedPlayMs
        val remaining = (threshold - already).coerceAtLeast(1_000L)
        timerJob = scope.launch {
            delay(remaining)
            synchronized(this@SolcoMediaListenerService) {
                val cur = currentSession ?: return@synchronized
                if (cur.key() != snap.key() || cur.scrobbled) return@synchronized
                val nowMs = System.currentTimeMillis()
                cur.playResumedAtMs?.let { resumed ->
                    cur.accumulatedPlayMs += (nowMs - resumed).coerceAtLeast(0L)
                    cur.playResumedAtMs = nowMs
                }
                checkAndCommitScrobble(cur)
            }
        }
    }

    private fun checkAndCommitScrobble(session: TrackSession) {
        if (session.scrobbled) return
        if (session.accumulatedPlayMs < thresholdFor(session)) return
        session.scrobbled = true
        val ev = ScrobbleNotificationEvent(
            uts = session.startedUts,
            artist = session.artist,
            track = session.track,
            album = session.album,
            packageName = session.pkg
        )
        scope.launch {
            persistLocalScrobble(ev)
            LocalScrobbleBus.emitScrobble(ev)
        }
    }

    private suspend fun persistLocalScrobble(ev: ScrobbleNotificationEvent) {
        val db = SolcoDatabase.getInstance(applicationContext)
        val dao = db.dao()
        val nowMs = System.currentTimeMillis()

        val nk = TextNormalizer.nameKey(ev.artist, ev.track, ev.album)
        val nid = TextNormalizer.nameIdHash(nk)

        val existingNames = dao.getAllNames().associateBy { it.id }
        if (!existingNames.containsKey(nid)) {
            val ne = NameEntity(
                id = nid,
                k = nk,
                artist = ev.artist,
                track = ev.track,
                album = ev.album,
                tid = null,
                st = "new",
                tries = 0,
                nt = 0L,
                u = nowMs
            )
            dao.upsertNames(listOf(ne))
            val namePayload = buildJsonObject {
                put("id", nid); put("k", nk); put("artist", ev.artist); put("track", ev.track)
                put("album", ev.album); put("tid", kotlinx.serialization.json.JsonNull)
                put("st", "new"); put("tries", 0); put("nt", 0L)
            }.toString()
            dao.enqueueOutbox(OutboxEntity("names:$nid", "names", nid, namePayload, nowMs))
        }

        val ym = Instant.ofEpochSecond(ev.uts).atZone(ZoneId.of("UTC"))
            .format(DateTimeFormatter.ofPattern("yyyy-MM"))
        val chunkId = "loc:$ym"
        val existingChunk = dao.getAllChunks().find { it.id == chunkId }
        val existingArr = existingChunk?.dataJson?.let {
            runCatching { json.parseToJsonElement(it).jsonArray }.getOrNull()
        } ?: JsonArray(emptyList())

        val pairs = mutableListOf<Pair<Long, String>>()
        val seen = HashSet<String>()
        for (el in existingArr) {
            val row = el.jsonArray
            val ts = row.getOrNull(0)?.jsonPrimitive?.longOrNull ?: continue
            val id = row.getOrNull(1)?.jsonPrimitive?.contentOrNull ?: continue
            if (seen.add("$ts:$id")) pairs.add(ts to id)
        }

        // Prevent duplicate scrobble of the exact same song within 90 seconds
        val alreadyClose = pairs.any { it.second == nid && kotlin.math.abs(it.first - ev.uts) <= 90L }
        if (!alreadyClose && seen.add("${ev.uts}:$nid")) {
            pairs.add(ev.uts to nid)
            pairs.sortBy { it.first }
            val dataStr = buildJsonArray {
                for ((ts, id) in pairs) {
                    add(buildJsonArray { add(JsonPrimitive(ts)); add(JsonPrimitive(id)) })
                }
            }.toString()
            val ce = ChunkEntity(chunkId, "loc", dataStr, pairs.size, nowMs)
            dao.upsertChunks(listOf(ce))
            val chunkPayload = buildJsonObject {
                put("id", chunkId); put("src", "loc"); put("data", dataStr); put("n", pairs.size)
            }.toString()
            dao.enqueueOutbox(OutboxEntity("chunks:$chunkId", "chunks", chunkId, chunkPayload, nowMs))
        }
    }
}
