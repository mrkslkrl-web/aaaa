package app.solco.music.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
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

    private val _nowPlaying = MutableStateFlow<NowPlaying?>(null)
    val nowPlaying: StateFlow<NowPlaying?> = _nowPlaying.asStateFlow()

    private val _lastDetectedApp = MutableStateFlow<String?>(null)
    val lastDetectedApp: StateFlow<String?> = _lastDetectedApp.asStateFlow()

    private val _scrobbles = MutableSharedFlow<ScrobbleNotificationEvent>(extraBufferCapacity = 64)
    val scrobbles: SharedFlow<ScrobbleNotificationEvent> = _scrobbles.asSharedFlow()

    fun setConnected(connected: Boolean) {
        _isConnected.value = connected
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

    fun isIgnoringBatteryOptimizations(ctx: Context): Boolean {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isIgnoringBatteryOptimizations(ctx.packageName)
    }

    fun isEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_ENABLED, true)

    fun setEnabled(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun recordScrobbleDiagnostics(ctx: Context, artist: String, track: String, pkg: String) {
        val p = prefs(ctx)
        val today = LocalDate.now().toString()
        val prevDay = p.getString(KEY_TODAY_DAY, "")
        val count = if (prevDay == today) p.getInt(KEY_TODAY_COUNT, 0) + 1 else 1
        p.edit()
            .putString(KEY_TODAY_DAY, today)
            .putInt(KEY_TODAY_COUNT, count)
            .putString(KEY_LAST_SCROBBLE_TEXT, "$track — $artist ($pkg)")
            .putLong(KEY_LAST_SCROBBLE_AT, System.currentTimeMillis())
            .apply()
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
        if (KNOWN_MUSIC_FRAGMENTS.any { lower.contains(it) }) return true
        if (DEFAULT_IGNORED_FRAGMENTS.any { lower.contains(it) }) return false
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
 * Rock-solid Android MediaSession + Notification listener service.
 *
 * Fixes all background reliability pitfalls:
 * 1. Uses SystemClock.elapsedRealtime() and NEVER cancels an active scrobble timer on player tick updates.
 * 2. Evaluates threshold immediately on EVERY playback/metadata/notification event (works even when screen is off in Doze!).
 * 3. Hooks BOTH MediaSessionManager.OnActiveSessionsChangedListener AND onNotificationPosted(EXTRA_MEDIA_SESSION).
 * 4. Exposes real connection state and auto-rebinds via requestRebind() + component toggle when Android drops the binder.
 */
class SolcoMediaListenerService : NotificationListenerService() {

    companion object {
        /**
         * Forces Android to rebind the NotificationListenerService if permission is granted
         * but Android disconnected it (e.g. overnight Doze kill or after an APK update).
         */
        fun requestRebindIfNeeded(ctx: Context, forceToggle: Boolean = false) {
            if (!ScrobblerPrefs.hasNotificationListenerPermission(ctx)) return
            val cn = ComponentName(ctx.applicationContext, SolcoMediaListenerService::class.java)
            if (forceToggle || !LocalScrobbleBus.isConnected.value) {
                runCatching {
                    requestRebind(cn)
                }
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
        }
    }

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
        var playResumedRealtimeMs: Long? = null,
        var scrobbled: Boolean = false
    ) {
        fun key(): String = "${pkg.lowercase()}|${TextNormalizer.norm(artist)}|${TextNormalizer.norm(track)}"
    }

    @Volatile
    private var currentSession: TrackSession? = null
    private var timerJob: Job? = null
    private var timerKey: String? = null

    private val sessionsChangedListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        syncControllers(controllers.orEmpty())
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        LocalScrobbleBus.setConnected(true)
        attachMediaSessionManager()
    }

    override fun onListenerDisconnected() {
        LocalScrobbleBus.setConnected(false)
        super.onListenerDisconnected()
        runCatching {
            requestRebind(ComponentName(this, SolcoMediaListenerService::class.java))
        }
    }

    override fun onCreate() {
        super.onCreate()
        attachMediaSessionManager()
    }

    override fun onDestroy() {
        LocalScrobbleBus.setConnected(false)
        // Finalize any pending session that already passed threshold before OS tears down service
        synchronized(this) {
            currentSession?.let {
                flushAccumulated(it, SystemClock.elapsedRealtime())
                checkAndCommitScrobble(it)
            }
        }
        detachAll()
        scope.cancel()
        super.onDestroy()
    }

    /**
     * Secondary trigger: whenever a media notification updates (e.g. Spotishit/Spotify changes song while screen is off),
     * grab its MediaSession.Token directly so we NEVER miss a session even if OnActiveSessionsChanged didn't fire!
     */
    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName.orEmpty()
        if (pkg.isBlank() || pkg == packageName) return
        val extras = sbn.notification?.extras ?: return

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
            // Also make sure MediaSessionManager is attached
            if (mediaSessionManager == null) attachMediaSessionManager()
        }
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
        timerKey = null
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
                }
            }
        }
        ctrl.registerCallback(cb)
        activeCallbacks[ctrl] = cb
        handleControllerUpdate(ctrl)
    }

    @Synchronized
    private fun syncControllers(controllers: List<MediaController>) {
        val currentTokens = controllers.map { it.sessionToken }.toSet()
        val toRemove = activeCallbacks.keys.filter { it.sessionToken !in currentTokens }
        for (c in toRemove) {
            activeCallbacks.remove(c)?.let { runCatching { c.unregisterCallback(it) } }
        }
        for (ctrl in controllers) {
            attachSingleController(ctrl)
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
        val stateCode = pb?.state ?: PlaybackState.STATE_NONE
        val isPlaying = stateCode == PlaybackState.STATE_PLAYING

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

        val nowRt = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        val nowSec = nowWall / 1000L

        if (track.isBlank() || artist.isBlank()) {
            if (!isPlaying && currentSession?.pkg == pkg) {
                pauseCurrentSession(nowRt)
            }
            return
        }

        val newKey = "${pkg.lowercase()}|${TextNormalizer.norm(artist)}|${TextNormalizer.norm(track)}"
        val prev = currentSession

        if (prev != null && prev.key() == newKey) {
            // Update accumulated play time on EVERY callback so timer never drifts & screen-off plays always count!
            if (prev.playResumedRealtimeMs != null) {
                val delta = (nowRt - prev.playResumedRealtimeMs!!).coerceAtLeast(0L)
                prev.accumulatedPlayMs += delta
                prev.playResumedRealtimeMs = if (isPlaying) nowRt else null
            } else if (isPlaying) {
                prev.playResumedRealtimeMs = nowRt
            }

            // Immediately commit scrobble if threshold is already reached (independent of coroutine delay!)
            checkAndCommitScrobble(prev)

            // Detect track repeat (same track restarted near 0:00 after already being scrobbled)
            val posMs = pb?.position ?: -1L
            if (prev.scrobbled && isPlaying && posMs in 0L..5_000L && prev.accumulatedPlayMs > 28_000L) {
                currentSession = TrackSession(
                    pkg = pkg, artist = artist.trim(), track = track.trim(), album = album.trim(),
                    durationMs = durMs, artUri = artUri, startedUts = nowSec,
                    accumulatedPlayMs = 0L, playResumedRealtimeMs = nowRt, scrobbled = false
                )
                ensureScrobbleTimer()
                return
            }

            if (isPlaying) {
                LocalScrobbleBus.publishNowPlaying(
                    NowPlaying(prev.artist, prev.track, prev.album, prev.artUri, nowWall),
                    pkg
                )
                if (!prev.scrobbled) ensureScrobbleTimer()
            } else if (stateCode == PlaybackState.STATE_PAUSED || stateCode == PlaybackState.STATE_STOPPED) {
                timerJob?.cancel()
                timerKey = null
                LocalScrobbleBus.publishNowPlaying(null, null)
            }
            return
        }

        // Different track started — finalize previous session (this catches plays even if Doze froze the timer!)
        if (prev != null) {
            flushAccumulated(prev, nowRt)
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
                playResumedRealtimeMs = nowRt,
                scrobbled = false
            )
            LocalScrobbleBus.publishNowPlaying(
                NowPlaying(artist.trim(), track.trim(), album.trim(), artUri, nowWall),
                pkg
            )
            ensureScrobbleTimer()
        } else if (prev?.pkg == pkg) {
            currentSession = null
            timerJob?.cancel()
            timerKey = null
            LocalScrobbleBus.publishNowPlaying(null, null)
        }
    }

    private fun pauseCurrentSession(nowRt: Long) {
        val cur = currentSession ?: return
        flushAccumulated(cur, nowRt)
        checkAndCommitScrobble(cur)
        timerJob?.cancel()
        timerKey = null
        LocalScrobbleBus.publishNowPlaying(null, null)
    }

    private fun flushAccumulated(session: TrackSession, nowRt: Long) {
        val resumedAt = session.playResumedRealtimeMs ?: return
        val delta = (nowRt - resumedAt).coerceAtLeast(0L)
        session.accumulatedPlayMs += delta
        session.playResumedRealtimeMs = null
    }

    private fun thresholdFor(session: TrackSession): Long {
        return when {
            session.durationMs in 10_000L..60_000L -> (session.durationMs / 2L).coerceAtLeast(15_000L)
            else -> 30_000L
        }
    }

    /**
     * Starts a scrobble timer ONLY if one isn't already running for the current track!
     * Fixes the critical bug where player seekbar ticks kept cancelling & resetting the 30s timer forever.
     */
    private fun ensureScrobbleTimer() {
        val snap = currentSession ?: return
        if (snap.scrobbled) return
        val key = snap.key()
        if (timerJob?.isActive == true && timerKey == key) return

        timerJob?.cancel()
        timerKey = key
        val threshold = thresholdFor(snap)
        val remaining = (threshold - snap.accumulatedPlayMs).coerceAtLeast(1_000L)
        timerJob = scope.launch {
            delay(remaining)
            synchronized(this@SolcoMediaListenerService) {
                val cur = currentSession ?: return@synchronized
                if (cur.key() != key || cur.scrobbled) return@synchronized
                val nowRt = SystemClock.elapsedRealtime()
                cur.playResumedRealtimeMs?.let { resumed ->
                    cur.accumulatedPlayMs += (nowRt - resumed).coerceAtLeast(0L)
                    cur.playResumedRealtimeMs = nowRt
                }
                checkAndCommitScrobble(cur)
                if (!cur.scrobbled && cur.playResumedRealtimeMs != null) {
                    timerKey = null
                    ensureScrobbleTimer()
                }
            }
        }
    }

    private fun checkAndCommitScrobble(session: TrackSession) {
        if (session.scrobbled) return
        if (session.accumulatedPlayMs < thresholdFor(session)) return
        session.scrobbled = true
        timerJob?.cancel()
        timerKey = null
        val ev = ScrobbleNotificationEvent(
            uts = session.startedUts,
            artist = session.artist,
            track = session.track,
            album = session.album,
            packageName = session.pkg
        )
        ScrobblerPrefs.recordScrobbleDiagnostics(applicationContext, ev.artist, ev.track, ev.packageName)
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
                put("album", ev.album); put("tid", JsonNull)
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

        val alreadyClose = pairs.any { it.second == nid && abs(it.first - ev.uts) <= 90L }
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
