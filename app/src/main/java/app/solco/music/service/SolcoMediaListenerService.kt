package app.solco.music.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.solco.music.MainActivity
import app.solco.music.R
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs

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
    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _isForegroundProtected = MutableStateFlow(false)
    val isForegroundProtected: StateFlow<Boolean> = _isForegroundProtected.asStateFlow()

    private val _nowPlaying = MutableStateFlow<NowPlaying?>(null)
    val nowPlaying: StateFlow<NowPlaying?> = _nowPlaying.asStateFlow()

    private val _lastDetectedApp = MutableStateFlow<String?>(null)
    val lastDetectedApp: StateFlow<String?> = _lastDetectedApp.asStateFlow()

    private val _scrobbles = MutableSharedFlow<ScrobbleNotificationEvent>(extraBufferCapacity = 64)
    val scrobbles: SharedFlow<ScrobbleNotificationEvent> = _scrobbles.asSharedFlow()

    fun setConnected(connected: Boolean) {
        _isConnected.value = connected
    }

    fun setForegroundProtected(active: Boolean) {
        _isForegroundProtected.value = active
    }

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
    private const val KEY_KEEP_ALIVE_NOTIF = "keep_alive_notif"
    private const val KEY_SEEN_PKGS = "seen_pkgs"
    private const val KEY_DISABLED_PKGS = "disabled_pkgs"
    private const val KEY_ALLOWED_PKGS = "allowed_pkgs"
    private const val KEY_LAST_SCROBBLE_TEXT = "last_scrobble_text"
    private const val KEY_LAST_SCROBBLE_AT = "last_scrobble_at"
    private const val KEY_TODAY_DAY = "today_day"
    private const val KEY_TODAY_COUNT = "today_count"

    private val DEFAULT_IGNORED_FRAGMENTS = listOf(
        "whatsapp", "telegram", "instagram", "tiktok", "musically", "facebook", "snapchat",
        "twitter", "reddit", "netflix", "primevideo", "disney", "twitch", "chrome", "firefox",
        "brave", "opera", "edge", "dialer", "telecom", "incallui", "gallery", "photos", "camera",
        "podcast", "audible"
    )

    private val KNOWN_MUSIC_FRAGMENTS = listOf(
        "spotify", "spotishit", "obelisk", "melo", "music", "deezer", "tidal", "soundcloud", "apple",
        "bandcamp", "poweramp", "symfonium", "plexamp", "musicolet", "aimp", "blackplayer",
        "pulsar", "retro", "metrolist", "innertune", "outertune", "rimusic", "vimusic", "simpmusic",
        "ytm", "youtube.music", "xmanager", "echo"
    )

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun hasNotificationListenerPermission(ctx: Context): Boolean {
        val enabled = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
        return enabled.split(':').any { flat ->
            ComponentName.unflattenFromString(flat)?.packageName == ctx.packageName
        }
    }

    fun hasPostNotificationsPermission(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun isIgnoringBatteryOptimizations(ctx: Context): Boolean {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isIgnoringBatteryOptimizations(ctx.packageName)
    }

    fun isEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_ENABLED, true)

    fun setEnabled(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun isKeepAliveNotificationEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean(KEY_KEEP_ALIVE_NOTIF, true)

    fun setKeepAliveNotificationEnabled(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_KEEP_ALIVE_NOTIF, enabled).apply()
    }

    fun isKnownMusicApp(pkg: String): Boolean {
        val lower = pkg.lowercase()
        if (DEFAULT_IGNORED_FRAGMENTS.any { lower.contains(it) }) return false
        return KNOWN_MUSIC_FRAGMENTS.any { lower.contains(it) }
    }

    fun recordScrobbleDiagnostics(ctx: Context, artist: String, track: String, pkg: String): Int {
        val p = prefs(ctx)
        val today = LocalDate.now().toString()
        val prevDay = p.getString(KEY_TODAY_DAY, "")
        val count = if (prevDay == today) p.getInt(KEY_TODAY_COUNT, 0) + 1 else 1
        p.edit()
            .putString(KEY_TODAY_DAY, today)
            .putInt(KEY_TODAY_COUNT, count)
            .putString(KEY_LAST_SCROBBLE_TEXT, "$track — $artist")
            .putLong(KEY_LAST_SCROBBLE_AT, System.currentTimeMillis())
            .apply()
        return count
    }

    fun getTodayCount(ctx: Context): Int {
        val p = prefs(ctx)
        return if (p.getString(KEY_TODAY_DAY, "") == LocalDate.now().toString()) p.getInt(KEY_TODAY_COUNT, 0) else 0
    }

    fun getLastScrobbleInfo(ctx: Context): Pair<String?, Long> {
        val p = prefs(ctx)
        return p.getString(KEY_LAST_SCROBBLE_TEXT, null) to p.getLong(KEY_LAST_SCROBBLE_AT, 0L)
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
        // Check ignored apps BEFORE music fragments so e.g. TikTok ("musically") never matches "music"
        if (DEFAULT_IGNORED_FRAGMENTS.any { lower.contains(it) }) return false
        if (KNOWN_MUSIC_FRAGMENTS.any { lower.contains(it) }) return true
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
 * Pure, deterministic session state machine for scrobbling (unit-tested independently of Android OS).
 *
 * Guarantees:
 * - Paused/stopped callbacks from OTHER apps NEVER disturb the currently playing session.
 * - Buffering on the same track pauses accumulation without losing progress or clearing session.
 * - Track switches and pauses always flush accumulated time via monotonic elapsedRealtime().
 * - Same track restarted from 0:00 after advancing past 15s & scrobbling starts a fresh play
 *   (and players stuck at position==0 NEVER trigger false repeats!).
 */
internal class ScrobbleSessionTracker {
    data class TrackSession(
        val pkg: String,
        val artist: String,
        val track: String,
        var album: String,
        var durationMs: Long,
        var artUri: String?,
        val startedUts: Long,
        var accumulatedPlayMs: Long = 0L,
        var playResumedRealtimeMs: Long? = null,
        var scrobbled: Boolean = false,
        var maxObservedPosMs: Long = -1L
    ) {
        fun key(): String = "${pkg.lowercase()}|${TextNormalizer.norm(artist)}|${TextNormalizer.norm(track)}"
    }

    data class UpdateResult(
        val committedScrobble: ScrobbleNotificationEvent? = null,
        val activeSession: TrackSession? = null,
        val isPlayingNow: Boolean = false,
        val clearNowPlaying: Boolean = false
    )

    var currentSession: TrackSession? = null
        private set

    fun thresholdFor(session: TrackSession): Long = when {
        session.durationMs in 10_000L..60_000L -> (session.durationMs / 2L).coerceAtLeast(15_000L)
        else -> 30_000L
    }

    fun remainingMs(session: TrackSession): Long =
        (thresholdFor(session) - session.accumulatedPlayMs).coerceAtLeast(1_000L)

    fun onMediaUpdate(
        pkg: String,
        artist: String,
        track: String,
        album: String,
        durationMs: Long,
        artUri: String?,
        isPlaying: Boolean,
        isBuffering: Boolean,
        isPausedOrStopped: Boolean,
        positionMs: Long,
        nowRt: Long,
        nowSec: Long
    ): UpdateResult {
        val prev = currentSession

        // Blank metadata: only pause if it belongs to the currently active package
        if (track.isBlank() || artist.isBlank()) {
            if (!isPlaying && !isBuffering && prev != null && prev.pkg == pkg) {
                flushAccumulated(prev, nowRt)
                val committed = maybeCommit(prev)
                return UpdateResult(committedScrobble = committed, activeSession = prev, isPlayingNow = false, clearNowPlaying = true)
            }
            return UpdateResult(activeSession = prev, isPlayingNow = prev?.playResumedRealtimeMs != null)
        }

        val newKey = "${pkg.lowercase()}|${TextNormalizer.norm(artist)}|${TextNormalizer.norm(track)}"

        // Same track update
        if (prev != null && prev.key() == newKey) {
            // Enrich metadata if player sent partial fields initially
            if (prev.album.isBlank() && album.isNotBlank()) prev.album = album.trim()
            if (prev.durationMs <= 0L && durationMs > 0L) prev.durationMs = durationMs
            if (prev.artUri.isNullOrBlank() && !artUri.isNullOrBlank()) prev.artUri = artUri

            if (prev.playResumedRealtimeMs != null) {
                val delta = (nowRt - prev.playResumedRealtimeMs!!).coerceAtLeast(0L)
                prev.accumulatedPlayMs += delta
                prev.playResumedRealtimeMs = if (isPlaying) nowRt else null
            } else if (isPlaying) {
                prev.playResumedRealtimeMs = nowRt
            }

            val committed = maybeCommit(prev)

            // Detect genuine repeat:
            // 1. Playback position previously advanced past 15s and then wrapped back to 0..5s, OR
            // 2. At least 85% of the track duration has elapsed and the player reports a fresh
            //    non-zero position near start (1..5s) — static pos==0 players still never false-repeat.
            val elapsedFullTrack = prev.durationMs >= 30_000L &&
                prev.accumulatedPlayMs >= (prev.durationMs * 85L / 100L)
            val sawGenuineRestart =
                (prev.maxObservedPosMs >= 15_000L && positionMs in 0L..5_000L) ||
                    (positionMs in 1L..5_000L && elapsedFullTrack)
            if (positionMs >= 0L && positionMs > prev.maxObservedPosMs) {
                prev.maxObservedPosMs = positionMs
            }

            if (prev.scrobbled && isPlaying && sawGenuineRestart && prev.accumulatedPlayMs > 28_000L) {
                val next = TrackSession(
                    pkg = pkg, artist = artist.trim(), track = track.trim(),
                    album = album.trim().ifBlank { prev.album },
                    durationMs = if (durationMs > 0L) durationMs else prev.durationMs,
                    artUri = artUri ?: prev.artUri,
                    startedUts = nowSec,
                    accumulatedPlayMs = 0L, playResumedRealtimeMs = nowRt, scrobbled = false,
                    maxObservedPosMs = positionMs
                )
                currentSession = next
                return UpdateResult(committedScrobble = committed, activeSession = next, isPlayingNow = true)
            }

            if (isPlaying) {
                return UpdateResult(committedScrobble = committed, activeSession = prev, isPlayingNow = true)
            }
            if (isBuffering) {
                // Keep session & NowPlaying alive during transient network buffering
                return UpdateResult(committedScrobble = committed, activeSession = prev, isPlayingNow = false)
            }
            if (isPausedOrStopped) {
                return UpdateResult(committedScrobble = committed, activeSession = prev, isPlayingNow = false, clearNowPlaying = true)
            }
            return UpdateResult(committedScrobble = committed, activeSession = prev, isPlayingNow = false)
        }

        // CRITICAL FIX: A paused/stopped/buffering update from a DIFFERENT app must NEVER disturb prev!
        if (!isPlaying && prev != null && prev.pkg != pkg) {
            return UpdateResult(activeSession = prev, isPlayingNow = prev.playResumedRealtimeMs != null)
        }

        // Different track from same app, or another app started actually playing -> finalize prev
        var committed: ScrobbleNotificationEvent? = null
        if (prev != null) {
            flushAccumulated(prev, nowRt)
            committed = maybeCommit(prev)
        }

        if (isPlaying) {
            val next = TrackSession(
                pkg = pkg,
                artist = artist.trim(),
                track = track.trim(),
                album = album.trim(),
                durationMs = durationMs,
                artUri = artUri,
                startedUts = nowSec,
                accumulatedPlayMs = 0L,
                playResumedRealtimeMs = nowRt,
                scrobbled = false,
                maxObservedPosMs = positionMs
            )
            currentSession = next
            return UpdateResult(committedScrobble = committed, activeSession = next, isPlayingNow = true)
        }

        if (prev?.pkg == pkg) {
            currentSession = null
            return UpdateResult(committedScrobble = committed, activeSession = null, isPlayingNow = false, clearNowPlaying = true)
        }
        return UpdateResult(committedScrobble = committed, activeSession = prev, isPlayingNow = prev?.playResumedRealtimeMs != null)
    }

    fun onPackageEnded(pkg: String, nowRt: Long): UpdateResult {
        val prev = currentSession ?: return UpdateResult()
        if (prev.pkg != pkg) return UpdateResult(activeSession = prev, isPlayingNow = prev.playResumedRealtimeMs != null)
        flushAccumulated(prev, nowRt)
        val committed = maybeCommit(prev)
        currentSession = null
        return UpdateResult(committedScrobble = committed, activeSession = null, isPlayingNow = false, clearNowPlaying = true)
    }

    fun onTick(nowRt: Long): ScrobbleNotificationEvent? {
        val cur = currentSession ?: return null
        if (cur.scrobbled) return null
        cur.playResumedRealtimeMs?.let { resumed ->
            cur.accumulatedPlayMs += (nowRt - resumed).coerceAtLeast(0L)
            cur.playResumedRealtimeMs = nowRt
        }
        return maybeCommit(cur)
    }

    fun onFinalizeAll(nowRt: Long): ScrobbleNotificationEvent? {
        val cur = currentSession ?: return null
        flushAccumulated(cur, nowRt)
        return maybeCommit(cur)
    }

    private fun flushAccumulated(session: TrackSession, nowRt: Long) {
        val resumedAt = session.playResumedRealtimeMs ?: return
        val delta = (nowRt - resumedAt).coerceAtLeast(0L)
        session.accumulatedPlayMs += delta
        session.playResumedRealtimeMs = null
    }

    private fun maybeCommit(session: TrackSession): ScrobbleNotificationEvent? {
        if (session.scrobbled) return null
        if (session.accumulatedPlayMs < thresholdFor(session)) return null
        session.scrobbled = true
        return ScrobbleNotificationEvent(
            uts = session.startedUts,
            artist = session.artist,
            track = session.track,
            album = session.album,
            packageName = session.pkg
        )
    }
}

/**
 * Bulletproof Android MediaSession + Notification listener service (v2.5.0).
 *
 * Reliability stack:
 * 1. Runs with silent Foreground Service protection (specialUse) + live "✅ Registrato" status notification.
 * 2. Pure ScrobbleSessionTracker immune to multi-app interference & buffering glitches.
 * 3. Non-resetting timer + 15s active-playback heartbeat (0% battery when paused) + event-driven fallback.
 * 4. Hooks BOTH MediaSessionManager AND onNotificationPosted (including MediaStyle text fallback).
 * 5. Serialized Mutex + application-lifetime persistScope so SQLite writes never race or get cancelled in onDestroy().
 * 6. Auto-rebinds on boot, app update, app launch, and OS disconnect.
 */
class SolcoMediaListenerService : NotificationListenerService() {

    companion object {
        private const val CHANNEL_ID = "solco_tracker_status"
        private const val NOTIF_ID = 4401

        // Process-wide scope & mutex so persistence is NEVER cancelled by Service.onDestroy() and never races
        private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val persistMutex = Mutex()
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        @Volatile
        private var activeInstance: SolcoMediaListenerService? = null

        fun requestRebindIfNeeded(ctx: Context, forceToggle: Boolean = false) {
            if (!ScrobblerPrefs.hasNotificationListenerPermission(ctx)) return
            val cn = ComponentName(ctx.applicationContext, SolcoMediaListenerService::class.java)
            if (forceToggle || !LocalScrobbleBus.isConnected.value) {
                runCatching { requestRebind(cn) }
                if (forceToggle) {
                    runCatching {
                        val pm = ctx.applicationContext.packageManager
                        pm.setComponentEnabledSetting(
                            cn,
                            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                            PackageManager.DONT_KILL_APP
                        )
                        pm.setComponentEnabledSetting(
                            cn,
                            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                            PackageManager.DONT_KILL_APP
                        )
                        requestRebind(cn)
                    }
                }
            }
            activeInstance?.refreshForegroundState()
        }

        fun refreshNotification(ctx: Context) {
            val inst = activeInstance
            if (inst != null) {
                inst.refreshForegroundState()
            } else if (!ScrobblerPrefs.isKeepAliveNotificationEnabled(ctx) || !ScrobblerPrefs.isEnabled(ctx)) {
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                nm?.cancel(NOTIF_ID)
                LocalScrobbleBus.setForegroundProtected(false)
            }
        }

        internal suspend fun persistLocalScrobble(ctx: Context, ev: ScrobbleNotificationEvent): Boolean = persistMutex.withLock {
            val db = SolcoDatabase.getInstance(ctx.applicationContext)
            val dao = db.dao()
            val nowMs = System.currentTimeMillis()

            val nk = TextNormalizer.nameKey(ev.artist, ev.track, ev.album)
            val nid = TextNormalizer.nameIdHash(nk)

            if (dao.getNameById(nid) == null) {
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
                    put("album", ev.album); put("tid", JsonNull)
                    put("st", "new"); put("tries", 0); put("nt", 0L)
                }.toString()
                dao.enqueueOutbox(OutboxEntity("names:$nid", "names", nid, namePayload, nowMs))
            }

            val ym = Instant.ofEpochSecond(ev.uts).atZone(ZoneId.of("UTC"))
                .format(DateTimeFormatter.ofPattern("yyyy-MM"))
            val chunkId = "loc:$ym"
            val existingChunk = dao.getChunkById(chunkId)
            val existingArr = existingChunk?.dataJson?.let {
                runCatching { json.parseToJsonElement(it).jsonArray }.getOrNull()
            } ?: JsonArray(emptyList())

            val pairs = mutableListOf<Pair<Long, String>>()
            val seen = HashSet<String>()
            for (el in existingArr) {
                val row = el as? JsonArray ?: continue
                val ts = row.getOrNull(0)?.jsonPrimitive?.longOrNull ?: continue
                val id = row.getOrNull(1)?.jsonPrimitive?.contentOrNull ?: continue
                if (seen.add("$ts:$id")) pairs.add(ts to id)
            }

            val alreadyClose = pairs.any { it.second == nid && abs(it.first - ev.uts) <= 25L }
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
                return@withLock true
            }
            false
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var mediaSessionManager: MediaSessionManager? = null
    private val activeCallbacks = LinkedHashMap<MediaController, MediaController.Callback>()
    private val tracker = ScrobbleSessionTracker()

    private var timerJob: Job? = null
    private var timerKey: String? = null
    private var heartbeatJob: Job? = null
    private var isInForeground = false

    private val sessionsChangedListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        syncControllers(controllers.orEmpty())
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        ensureNotificationChannel()
        attachMediaSessionManager()
        refreshForegroundState()
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        activeInstance = this
        LocalScrobbleBus.setConnected(true)
        ensureNotificationChannel()
        attachMediaSessionManager()
        refreshForegroundState()
    }

    override fun onListenerDisconnected() {
        LocalScrobbleBus.setConnected(false)
        super.onListenerDisconnected()
        runCatching {
            requestRebind(ComponentName(this, SolcoMediaListenerService::class.java))
        }
    }

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        scope.cancel()
        LocalScrobbleBus.setConnected(false)
        LocalScrobbleBus.setForegroundProtected(false)
        synchronized(this) {
            tracker.onFinalizeAll(SystemClock.elapsedRealtime())?.let { ev ->
                commitScrobbleEvent(ev)
            }
        }
        detachAll()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName.orEmpty()
        if (pkg.isBlank() || pkg == packageName) return
        val notif = sbn.notification ?: return
        val extras = notif.extras ?: return

        @Suppress("DEPRECATION")
        val token: MediaSession.Token? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            extras.getParcelable(Notification.EXTRA_MEDIA_SESSION, MediaSession.Token::class.java)
        } else {
            extras.getParcelable(Notification.EXTRA_MEDIA_SESSION)
        }

        if (token != null) {
            LocalScrobbleBus.setConnected(true)
            synchronized(this) {
                val existing = activeCallbacks.keys.firstOrNull { it.sessionToken == token }
                if (existing != null) {
                    handleControllerUpdate(existing)
                } else {
                    runCatching {
                        val ctrl = MediaController(this, token)
                        attachSingleController(ctrl)
                    }
                }
            }
            if (mediaSessionManager == null) attachMediaSessionManager()
            return
        }

        // Fallback ONLY for genuine MediaStyle or CATEGORY_TRANSPORT notifications without EXTRA_MEDIA_SESSION
        val template = extras.getString(Notification.EXTRA_TEMPLATE).orEmpty()
        val isMediaStyle = template.contains("MediaStyle", ignoreCase = true)
        val isTransport = notif.category == Notification.CATEGORY_TRANSPORT
        if (isMediaStyle || isTransport) {
            // Only use notification text fallback if we don't already have a live MediaController for this package
            synchronized(this) {
                val hasControllerForPkg = activeCallbacks.keys.any { it.packageName == pkg }
                if (hasControllerForPkg) {
                    activeCallbacks.keys.filter { it.packageName == pkg }.forEach { handleControllerUpdate(it) }
                    return
                }
            }
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
            val sub = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
            if (title.isNotBlank() && text.isNotBlank()) {
                val isOngoing = (notif.flags and Notification.FLAG_ONGOING_EVENT) != 0
                handleFallbackNotificationTrack(pkg, title, text, sub, isOngoing)
            }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName.orEmpty()
        if (pkg.isBlank() || pkg == packageName) return
        synchronized(this) {
            val cur = tracker.currentSession ?: return
            if (cur.pkg != pkg) return
            val hasPlayingController = activeCallbacks.keys.any {
                it.packageName == pkg && it.playbackState?.state == PlaybackState.STATE_PLAYING
            }
            if (!hasPlayingController) {
                val res = tracker.onPackageEnded(pkg, SystemClock.elapsedRealtime())
                applyTrackerResult(res, pkg, System.currentTimeMillis())
            }
        }
    }

    private fun attachMediaSessionManager() {
        runCatching {
            val mgr = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return
            mediaSessionManager = mgr
            val cn = ComponentName(this, SolcoMediaListenerService::class.java)
            runCatching { mgr.removeOnActiveSessionsChangedListener(sessionsChangedListener) }
            mgr.addOnActiveSessionsChangedListener(sessionsChangedListener, cn, mainHandler)
            syncControllers(mgr.getActiveSessions(cn))
        }
    }

    private fun pollActiveControllers() {
        runCatching {
            val mgr = mediaSessionManager
                ?: (getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager)
                ?: return
            mediaSessionManager = mgr
            val cn = ComponentName(this, SolcoMediaListenerService::class.java)
            val controllers = mgr.getActiveSessions(cn)
            syncControllers(controllers)
        }
    }

    @Synchronized
    private fun detachAll() {
        timerJob?.cancel()
        timerKey = null
        heartbeatJob?.cancel()
        heartbeatJob = null
        runCatching { mediaSessionManager?.removeOnActiveSessionsChangedListener(sessionsChangedListener) }
        for ((ctrl, cb) in activeCallbacks) {
            runCatching { ctrl.unregisterCallback(cb) }
        }
        activeCallbacks.clear()
    }

    @Synchronized
    private fun attachSingleController(ctrl: MediaController) {
        if (activeCallbacks.keys.any { it.sessionToken == ctrl.sessionToken }) {
            handleControllerUpdate(ctrl)
            return
        }
        val cb = object : MediaController.Callback() {
            override fun onMetadataChanged(metadata: MediaMetadata?) {
                handleControllerUpdate(ctrl)
            }

            override fun onPlaybackStateChanged(state: PlaybackState?) {
                handleControllerUpdate(ctrl)
            }

            override fun onSessionDestroyed() {
                synchronized(this@SolcoMediaListenerService) {
                    activeCallbacks.remove(ctrl)?.let { runCatching { ctrl.unregisterCallback(it) } }
                    val pkg = ctrl.packageName.orEmpty()
                    val stillHasPlaying = activeCallbacks.keys.any {
                        it.packageName == pkg && it.playbackState?.state == PlaybackState.STATE_PLAYING
                    }
                    if (!stillHasPlaying && tracker.currentSession?.pkg == pkg) {
                        val res = tracker.onPackageEnded(pkg, SystemClock.elapsedRealtime())
                        applyTrackerResult(res, pkg, System.currentTimeMillis())
                    }
                }
            }
        }
        ctrl.registerCallback(cb, mainHandler)
        activeCallbacks[ctrl] = cb
        handleControllerUpdate(ctrl)
    }

    @Synchronized
    private fun syncControllers(controllers: List<MediaController>) {
        val currentTokens = controllers.map { it.sessionToken }.toSet()
        val toRemove = activeCallbacks.keys.filter { it.sessionToken !in currentTokens }
        val removedPkgs = HashSet<String>()
        for (c in toRemove) {
            activeCallbacks.remove(c)?.let { runCatching { c.unregisterCallback(it) } }
            c.packageName?.takeIf { it.isNotBlank() }?.let { removedPkgs.add(it) }
        }
        for (ctrl in controllers) {
            attachSingleController(ctrl)
        }
        val activePkg = tracker.currentSession?.pkg
        if (activePkg != null && activePkg in removedPkgs) {
            val stillHasPlaying = activeCallbacks.keys.any {
                it.packageName == activePkg && it.playbackState?.state == PlaybackState.STATE_PLAYING
            }
            if (!stillHasPlaying) {
                val res = tracker.onPackageEnded(activePkg, SystemClock.elapsedRealtime())
                applyTrackerResult(res, activePkg, System.currentTimeMillis())
            }
        }
    }

    private fun isMissingArtist(raw: String): Boolean {
        val a = raw.trim()
        return a.isBlank() ||
            a.equals("<unknown>", true) ||
            a.equals("unknown", true) ||
            a.equals("unknown artist", true) ||
            a.equals("artista sconosciuto", true) ||
            a.equals("sconosciuto", true)
    }

    private fun cleanLocalMediaMetadata(
        pkg: String,
        rawTrack: String,
        rawArtist: String,
        rawAlbum: String
    ): Triple<String, String, String> {
        val extRegex = Regex("\\.(mp3|flac|m4a|wav|ogg|opus|aac|wma)$", RegexOption.IGNORE_CASE)
        var track = extRegex.replace(rawTrack.trim(), "").trim()
        var artist = rawArtist.trim()
        val album = rawAlbum.trim().let { al ->
            if (al.equals("<unknown>", true) || al.equals("unknown", true) || al.equals("unknown album", true)) "" else al
        }
        if (isMissingArtist(artist) && track.isNotBlank()) {
            // Try standard local filename pattern: "Artist - Track Title"
            val dashSep = when {
                track.contains(" - ") -> " - "
                track.contains(" – ") -> " – "
                track.contains(" — ") -> " — "
                else -> null
            }
            if (dashSep != null) {
                val left = track.substringBefore(dashSep).trim()
                val right = track.substringAfter(dashSep).trim()
                if (left.isNotBlank() && right.isNotBlank()) {
                    artist = left
                    track = right
                }
            }
            if (isMissingArtist(artist)) {
                artist = if (ScrobblerPrefs.isKnownMusicApp(pkg)) "File locale" else ""
            }
        }
        return Triple(track, artist, album)
    }

    @Synchronized
    private fun handleFallbackNotificationTrack(
        pkg: String,
        track: String,
        artist: String,
        album: String,
        isPlaying: Boolean
    ) {
        ScrobblerPrefs.recordSeenPackage(this, pkg)
        if (!ScrobblerPrefs.isEnabled(this) || !ScrobblerPrefs.isPackageAllowed(this, pkg)) return
        val (cleanTrack, cleanArtist, cleanAlbum) = cleanLocalMediaMetadata(pkg, track, artist, album)
        val nowRt = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        val res = tracker.onMediaUpdate(
            pkg = pkg, artist = cleanArtist, track = cleanTrack, album = cleanAlbum,
            durationMs = 0L, artUri = null,
            isPlaying = isPlaying, isBuffering = false, isPausedOrStopped = !isPlaying,
            positionMs = -1L, nowRt = nowRt, nowSec = nowWall / 1000L
        )
        applyTrackerResult(res, pkg, nowWall)
    }

    @Synchronized
    private fun handleControllerUpdate(ctrl: MediaController) {
        val pkg = ctrl.packageName.orEmpty()
        if (pkg.isBlank() || pkg == packageName) return
        ScrobblerPrefs.recordSeenPackage(this, pkg)
        if (!ScrobblerPrefs.isEnabled(this) || !ScrobblerPrefs.isPackageAllowed(this, pkg)) return

        val meta = ctrl.metadata
        val pb = ctrl.playbackState
        val stateCode = pb?.state ?: PlaybackState.STATE_NONE
        val isPlaying = stateCode == PlaybackState.STATE_PLAYING
        val isBuffering = stateCode == PlaybackState.STATE_BUFFERING ||
            stateCode == PlaybackState.STATE_CONNECTING ||
            stateCode == PlaybackState.STATE_FAST_FORWARDING ||
            stateCode == PlaybackState.STATE_REWINDING
        val isPausedOrStopped = stateCode == PlaybackState.STATE_PAUSED ||
            stateCode == PlaybackState.STATE_STOPPED ||
            stateCode == PlaybackState.STATE_ERROR ||
            stateCode == PlaybackState.STATE_NONE

        val rawTrack = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: ""
        val rawArtist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
            ?: ""
        val rawAlbum = meta?.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty()
        val (track, artist, album) = cleanLocalMediaMetadata(pkg, rawTrack, rawArtist, rawAlbum)
        val durMs = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L
        val artUri = meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_ART_URI)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)

        val nowRt = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()

        // Extrapolate live playback position using PlaybackState's lastPositionUpdateTime + playbackSpeed
        // so the 15s heartbeat sees the real live position instead of a stale 0ms snapshot!
        val livePositionMs = if (pb != null && pb.position >= 0L) {
            if (isPlaying && pb.lastPositionUpdateTime > 0L) {
                val dt = (nowRt - pb.lastPositionUpdateTime).coerceAtLeast(0L)
                val speed = pb.playbackSpeed.takeIf { it > 0f } ?: 1f
                val extrapolated = pb.position + (dt * speed).toLong()
                if (durMs > 0L) extrapolated.coerceAtMost(durMs) else extrapolated
            } else {
                pb.position
            }
        } else {
            -1L
        }

        val res = tracker.onMediaUpdate(
            pkg = pkg,
            artist = artist,
            track = track,
            album = album,
            durationMs = durMs,
            artUri = artUri,
            isPlaying = isPlaying,
            isBuffering = isBuffering,
            isPausedOrStopped = isPausedOrStopped,
            positionMs = livePositionMs,
            nowRt = nowRt,
            nowSec = nowWall / 1000L
        )
        applyTrackerResult(res, pkg, nowWall)
    }

    private fun applyTrackerResult(res: ScrobbleSessionTracker.UpdateResult, pkg: String, nowWall: Long) {
        res.committedScrobble?.let { ev ->
            timerJob?.cancel()
            timerKey = null
            commitScrobbleEvent(ev)
        }

        val active = res.activeSession
        if (res.isPlayingNow && active != null) {
            LocalScrobbleBus.publishNowPlaying(
                NowPlaying(active.artist, active.track, active.album, active.artUri, nowWall),
                active.pkg
            )
            if (!active.scrobbled) ensureScrobbleTimer(active)
            ensurePlaybackHeartbeat()
            updateStatusNotification()
        } else if (res.clearNowPlaying) {
            timerJob?.cancel()
            timerKey = null
            heartbeatJob?.cancel()
            heartbeatJob = null
            LocalScrobbleBus.publishNowPlaying(null, null)
            updateStatusNotification()
        } else if (res.committedScrobble != null) {
            updateStatusNotification()
        }
    }

    private fun ensureScrobbleTimer(snap: ScrobbleSessionTracker.TrackSession) {
        if (snap.scrobbled) return
        val key = snap.key()
        if (timerJob?.isActive == true && timerKey == key) return

        timerJob?.cancel()
        timerKey = key
        val remaining = tracker.remainingMs(snap)
        timerJob = scope.launch {
            delay(remaining)
            synchronized(this@SolcoMediaListenerService) {
                val cur = tracker.currentSession ?: return@synchronized
                if (cur !== snap || cur.scrobbled) return@synchronized
                val ev = tracker.onTick(SystemClock.elapsedRealtime())
                if (ev != null) {
                    timerKey = null
                    commitScrobbleEvent(ev)
                    updateStatusNotification()
                } else if (!cur.scrobbled && cur.playResumedRealtimeMs != null) {
                    timerKey = null
                    ensureScrobbleTimer(cur)
                }
            }
        }
    }

    /**
     * Lightweight 15-second heartbeat active ONLY while music is playing (0% battery when paused/idle).
     * Polls MediaSessionManager directly so even if a player stops emitting callbacks, we still catch
     * track progress and song transitions reliably.
     */
    private fun ensurePlaybackHeartbeat() {
        if (heartbeatJob?.isActive == true) return
        heartbeatJob = scope.launch {
            while (true) {
                delay(15_000L)
                val shouldContinue = synchronized(this@SolcoMediaListenerService) {
                    val cur = tracker.currentSession
                    if (cur != null && cur.playResumedRealtimeMs != null && !cur.scrobbled) {
                        tracker.onTick(SystemClock.elapsedRealtime())?.let { ev ->
                            commitScrobbleEvent(ev)
                            updateStatusNotification()
                        }
                    }
                    cur != null && cur.playResumedRealtimeMs != null
                }
                pollActiveControllers()
                if (!shouldContinue) break
            }
        }
    }

    private fun commitScrobbleEvent(ev: ScrobbleNotificationEvent) {
        val appCtx = applicationContext
        persistScope.launch {
            val saved = runCatching { persistLocalScrobble(appCtx, ev) }.getOrDefault(false)
            if (saved) {
                ScrobblerPrefs.recordScrobbleDiagnostics(appCtx, ev.artist, ev.track, ev.packageName)
                LocalScrobbleBus.emitScrobble(ev)
                activeInstance?.updateStatusNotification()
            }
        }
    }

    // ==================== SILENT FOREGROUND PROTECTION & LIVE STATUS NOTIFICATION ====================

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Tracciamento ascolti Solco",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Notifica silenziosa che mantiene attivo il tracciamento e conferma i brani registrati"
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildStatusNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val todayCount = ScrobblerPrefs.getTodayCount(this)
        val cur = synchronized(this) { tracker.currentSession?.copy() }
        val isPlaying = cur != null && cur.playResumedRealtimeMs != null

        val (title, subtitle) = when {
            cur != null && isPlaying && cur.scrobbled -> {
                "✅ Registrato: ${cur.track} — ${cur.artist}" to "Salvato su Solco · Oggi: $todayCount ascolti"
            }
            cur != null && isPlaying -> {
                "🎧 ${cur.track} — ${cur.artist}" to "In ascolto… · Oggi: $todayCount ascolti"
            }
            else -> {
                val lastText = ScrobblerPrefs.getLastScrobbleInfo(this).first
                val sub = if (lastText != null) "Ultimo: $lastText" else "Pronto a registrare i tuoi ascolti"
                "Solco attivo · Oggi: $todayCount ascolti" to sub
            }
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_solco)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(pi)
            .build()
    }

    fun refreshForegroundState() {
        val wantKeepAlive = ScrobblerPrefs.isEnabled(this) &&
            ScrobblerPrefs.isKeepAliveNotificationEnabled(this)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        if (!wantKeepAlive) {
            if (isInForeground) {
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                    } else {
                        @Suppress("DEPRECATION")
                        stopForeground(true)
                    }
                }
                isInForeground = false
            }
            nm.cancel(NOTIF_ID)
            LocalScrobbleBus.setForegroundProtected(false)
            return
        }

        ensureNotificationChannel()
        val notif = buildStatusNotification()
        val startedFg = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
            true
        }.getOrDefault(false)

        if (startedFg) {
            isInForeground = true
            LocalScrobbleBus.setForegroundProtected(true)
        } else {
            // Fallback: post silent status notification if OS deferred FGS start until next foreground entry
            isInForeground = false
            LocalScrobbleBus.setForegroundProtected(false)
            if (ScrobblerPrefs.hasPostNotificationsPermission(this)) {
                runCatching { nm.notify(NOTIF_ID, notif) }
            }
        }
    }

    private fun updateStatusNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (!ScrobblerPrefs.isEnabled(this) || !ScrobblerPrefs.isKeepAliveNotificationEnabled(this)) {
            if (isInForeground) {
                refreshForegroundState()
            } else {
                nm.cancel(NOTIF_ID)
            }
            return
        }
        if (!isInForeground) {
            refreshForegroundState()
            return
        }
        runCatching { nm.notify(NOTIF_ID, buildStatusNotification()) }
    }
}
