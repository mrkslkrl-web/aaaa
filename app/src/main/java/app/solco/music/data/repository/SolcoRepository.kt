package app.solco.music.data.repository

import android.content.Context
import android.net.Uri
import app.solco.music.data.local.AlbumEntity
import app.solco.music.data.local.ArtistEntity
import app.solco.music.data.local.ChunkEntity
import app.solco.music.data.local.KvEntity
import app.solco.music.data.local.NameEntity
import app.solco.music.data.local.NoteEntity
import app.solco.music.data.local.OutboxEntity
import app.solco.music.data.local.ReleaseCacheEntity
import app.solco.music.data.local.ReviewEntity
import app.solco.music.data.local.SolcoDatabase
import app.solco.music.data.local.SyncMetaEntity
import app.solco.music.data.local.TrackEntity
import app.solco.music.data.model.AlbumRecord
import app.solco.music.data.model.ArtistRecord
import app.solco.music.data.model.ChunkRecord
import app.solco.music.data.model.GoalPause
import app.solco.music.data.model.GoalsConfig
import app.solco.music.data.model.KvRecord
import app.solco.music.data.model.LastFmConfig
import app.solco.music.data.model.LastFmProfile
import app.solco.music.data.model.LastFmState
import app.solco.music.data.model.LastFmSyncStatus
import app.solco.music.data.model.MergeConfig
import app.solco.music.data.model.NameRecord
import app.solco.music.data.model.NoteRecord
import app.solco.music.data.model.NowPlaying
import app.solco.music.data.model.PeriodStats
import app.solco.music.data.model.ReleaseItem
import app.solco.music.data.model.ReleaseScanState
import app.solco.music.data.model.ResolvedArtist
import app.solco.music.data.model.ReviewRecord
import app.solco.music.data.model.SolcoModel
import app.solco.music.data.model.SpotifyConfig
import app.solco.music.data.model.TrackRecord
import app.solco.music.data.model.TrackReviewEntry
import app.solco.music.data.model.UwuTournament
import app.solco.music.data.remote.AuthSession
import app.solco.music.data.remote.FirebaseRestClient
import app.solco.music.data.remote.FullAlbumResult
import app.solco.music.data.remote.MatchedTrackResult
import app.solco.music.data.remote.MusicApiClients
import app.solco.music.domain.ModelEngine
import app.solco.music.domain.RatingEngine
import app.solco.music.domain.RawStoreSnapshot
import app.solco.music.domain.TextNormalizer
import coil.imageLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipInputStream

data class SolcoUiSnapshot(
    val phase: String = "boot", // "boot", "login", "ready"
    val userEmail: String? = null,
    val syncing: Boolean = false,
    val matching: Boolean = false,
    val matchProgress: String = "",
    val refreshingPhotos: Boolean = false,
    val photoProgress: String = "",
    val lastSyncMs: Long = 0L,
    val error: String? = null,
    val model: SolcoModel = SolcoModel(),
    val statsAll: PeriodStats = ModelEngine.computeStats(SolcoModel(), "all"),
    val reviews: Map<String, ReviewRecord> = emptyMap(),
    val notes: Map<String, NoteRecord> = emptyMap(),
    val kv: Map<String, KvRecord> = emptyMap(),
    val releases: List<ReleaseItem> = emptyList(),
    val releaseScan: ReleaseScanState = ReleaseScanState(),
    val localNowPlaying: NowPlaying? = null
) {
    private val json get() = SolcoRepository.json

    val lastFmConfig: LastFmConfig by lazy {
        kv["cfg.lastfm"]?.vJson?.let { runCatching { json.decodeFromString<LastFmConfig>(it) }.getOrNull() }
            ?: LastFmConfig()
    }

    val listenBrainzConfig: app.solco.music.data.model.ListenBrainzConfig by lazy {
        kv["cfg.lb"]?.vJson?.let { runCatching { json.decodeFromString<app.solco.music.data.model.ListenBrainzConfig>(it) }.getOrNull() }
            ?: app.solco.music.data.model.ListenBrainzConfig()
    }

    val spotifyConfig: SpotifyConfig by lazy {
        kv["cfg.spotify"]?.vJson?.let { runCatching { json.decodeFromString<SpotifyConfig>(it) }.getOrNull() }
            ?: SpotifyConfig()
    }

    val nowPlaying: NowPlaying? by lazy {
        localNowPlaying
            ?: kv["lb.now"]?.vJson?.let { runCatching { json.decodeFromString<NowPlaying>(it) }.getOrNull() }
            ?: kv["lfm.now"]?.vJson?.let { runCatching { json.decodeFromString<NowPlaying>(it) }.getOrNull() }
    }

    val listenBrainzProfile: app.solco.music.data.model.ListenBrainzProfile? by lazy {
        kv["lb.profile"]?.vJson?.let { runCatching { json.decodeFromString<app.solco.music.data.model.ListenBrainzProfile>(it) }.getOrNull() }
    }

    val listenBrainzStatus: app.solco.music.data.model.ListenBrainzSyncStatus? by lazy {
        kv["lb.status"]?.vJson?.let { runCatching { json.decodeFromString<app.solco.music.data.model.ListenBrainzSyncStatus>(it) }.getOrNull() }
    }

    val lastFmProfile: LastFmProfile? by lazy {
        kv["lfm.profile"]?.vJson?.let { runCatching { json.decodeFromString<LastFmProfile>(it) }.getOrNull() }
    }

    val lastFmStatus: LastFmSyncStatus? by lazy {
        kv["lfm.status"]?.vJson?.let { runCatching { json.decodeFromString<LastFmSyncStatus>(it) }.getOrNull() }
    }

    val goalsConfig: GoalsConfig by lazy {
        kv["goals"]?.vJson?.let { runCatching { json.decodeFromString<GoalsConfig>(it) }.getOrNull() }
            ?: GoalsConfig(
                album = app.solco.music.data.model.GoalRule(LocalDate.now().toString(), 1),
                track = app.solco.music.data.model.GoalRule(LocalDate.now().toString(), 1)
            )
    }

    val showCalculatedAlbumScore: Boolean by lazy {
        kv["ui.albumScore"]?.vJson?.trim() != "false"
    }

    val savedReleases: List<ReleaseItem> by lazy {
        kv["releases.saved"]?.vJson?.let { runCatching { json.decodeFromString<List<ReleaseItem>>(it) }.getOrNull() }
            ?: emptyList()
    }

    val tournaments: List<UwuTournament> by lazy {
        kv.values
            .filter { it.k.startsWith("uwu:") && it.vJson != "null" && it.vJson.isNotBlank() }
            .mapNotNull { runCatching { json.decodeFromString<UwuTournament>(it.vJson) }.getOrNull() }
            .sortedByDescending { it.updated.coerceAtLeast(it.created) }
    }

    val topMap: Map<String, Map<String, Int>> by lazy {
        kv["top"]?.vJson?.let { runCatching { json.decodeFromString<Map<String, Map<String, Int>>>(it) }.getOrNull() }
            ?: emptyMap()
    }

    val mergeConfig: MergeConfig by lazy {
        kv["merge"]?.vJson?.let { runCatching { json.decodeFromString<MergeConfig>(it) }.getOrNull() }
            ?: MergeConfig()
    }
}

data class ImportSummary(
    val filesParsed: Int,
    val totalEntries: Int,
    val keptPlays: Int,
    val skippedShort: Int,
    val skippedPodcasts: Int
)

class SolcoRepository(
    context: Context,
    private val db: SolcoDatabase = SolcoDatabase.getInstance(context.applicationContext),
    val firebase: FirebaseRestClient = FirebaseRestClient(context.applicationContext),
    val musicApi: MusicApiClients = MusicApiClients()
) {
    private val context: Context = context.applicationContext

    companion object {
        val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = true
            coerceInputValues = true
        }
        private val ALL_COLLECTIONS = listOf("kv", "chunks", "names", "tracks", "albums", "artists", "notes", "reviews")

        @Volatile
        private var INSTANCE: SolcoRepository? = null

        fun getInstance(context: Context): SolcoRepository =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: SolcoRepository(context.applicationContext).also { INSTANCE = it }
            }
    }

    private val dao = db.dao()
    private val syncMutex = Mutex()
    private val lbSyncMutex = Mutex()
    private val outboxMutex = Mutex()
    private val userWriteMutex = Mutex()
    private val unresolvedMatcherMutex = Mutex()
    private val stubResolverMutex = Mutex()
    private val photoRefreshMutex = Mutex()
    private val releaseMutex = Mutex()
    private val activeMatchers = AtomicInteger(0)
    private val sessionEpoch = AtomicLong(0L)

    @Volatile
    private var periodCachePair: Pair<SolcoModel, ConcurrentHashMap<String, PeriodStats>> =
        SolcoModel() to ConcurrentHashMap()

    private val enrichedDzIds: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val _state = MutableStateFlow(SolcoUiSnapshot())
    val state: StateFlow<SolcoUiSnapshot> = _state.asStateFlow()

    // Thread-safe in-memory mirrors for ultra-fast rebuilds across IO/Main threads
    private val kvMap = ConcurrentHashMap<String, KvRecord>()
    private val chunksMap = ConcurrentHashMap<String, ChunkRecord>()
    private val namesMap = ConcurrentHashMap<String, NameRecord>()
    private val tracksMap = ConcurrentHashMap<String, TrackRecord>()
    private val albumsMap = ConcurrentHashMap<String, AlbumRecord>()
    private val artistsMap = ConcurrentHashMap<String, ArtistRecord>()
    private val notesMap = ConcurrentHashMap<String, NoteRecord>()
    private val reviewsMap = ConcurrentHashMap<String, ReviewRecord>()

    private fun enterMatcher(initialProgress: String) {
        activeMatchers.incrementAndGet()
        _state.update { it.copy(matching = true, matchProgress = initialProgress) }
    }

    private fun exitMatcher() {
        val remaining = activeMatchers.decrementAndGet().coerceAtLeast(0)
        if (remaining == 0) {
            _state.update { it.copy(matching = false, matchProgress = "") }
        }
    }

    suspend fun boot() = withContext(Dispatchers.IO) {
        val session = firebase.currentSession()
        if (session == null) {
            _state.update { it.copy(phase = "login", userEmail = null) }
            return@withContext
        }
        loadLocalIntoMemory(session)
        _state.update { it.copy(phase = "ready", userEmail = session.email) }
        syncAll(runMatcher = true)
    }

    suspend fun signIn(email: String, pass: String) {
        val session = firebase.signIn(email, pass)
        onAuthenticated(session)
    }

    suspend fun signUp(email: String, pass: String) {
        val session = firebase.signUp(email, pass)
        onAuthenticated(session)
    }

    suspend fun sendPasswordReset(email: String) {
        firebase.sendPasswordReset(email)
    }

    private suspend fun onAuthenticated(session: AuthSession) = withContext(Dispatchers.IO) {
        sessionEpoch.incrementAndGet()
        val prevUid = dao.getMeta("uid")
        if (prevUid != null && prevUid != session.uid) {
            db.clearAllUserTables()
            enrichedDzIds.clear()
        }
        dao.putMeta(SyncMetaEntity("uid", session.uid))
        loadLocalIntoMemory(session)
        _state.update { it.copy(phase = "ready", userEmail = session.email, error = null) }
        syncAll(runMatcher = true)
    }

    suspend fun signOut() = withContext(Dispatchers.IO) {
        sessionEpoch.incrementAndGet()
        firebase.signOut()
        db.clearAllUserTables()
        kvMap.clear(); chunksMap.clear(); namesMap.clear(); tracksMap.clear()
        albumsMap.clear(); artistsMap.clear(); notesMap.clear(); reviewsMap.clear()
        enrichedDzIds.clear()
        periodCachePair = SolcoModel() to ConcurrentHashMap()
        _state.value = SolcoUiSnapshot(phase = "login")
    }

    private suspend fun loadLocalIntoMemory(session: AuthSession) {
        val kvs = dao.getAllKv().associate { it.k to it.toRecord() }
        val chs = dao.getAllChunks().associate { it.id to it.toRecord() }
        val nms = dao.getAllNames().associate { it.id to it.toRecord() }
        val trs = dao.getAllTracks().associate { it.id to it.toRecord() }
        val als = dao.getAllAlbums().associate { it.id to it.toRecord() }
        val ars = dao.getAllArtists().associate { it.id to it.toRecord() }
        val nts = dao.getAllNotes().associate { it.id to it.toRecord() }
        val rvs = dao.getAllReviews().associate { it.id to it.toRecord() }

        kvMap.clear(); kvMap.putAll(kvs)
        chunksMap.clear(); chunksMap.putAll(chs)
        namesMap.clear(); namesMap.putAll(nms)
        tracksMap.clear(); tracksMap.putAll(trs)
        albumsMap.clear(); albumsMap.putAll(als)
        artistsMap.clear(); artistsMap.putAll(ars)
        notesMap.clear(); notesMap.putAll(nts)
        reviewsMap.clear(); reviewsMap.putAll(rvs)

        val cachedReleases = dao.getReleases().mapNotNull {
            runCatching { json.decodeFromString<ReleaseItem>(it.payloadJson) }.getOrNull()
        }.distinctBy { it.id }
        rebuildModel(extraReleases = cachedReleases, email = session.email)
    }

    private fun rebuildModel(
        extraReleases: List<ReleaseItem>? = null,
        email: String? = _state.value.userEmail
    ) {
        val raw = RawStoreSnapshot(
            kv = kvMap.toMap(),
            chunks = chunksMap.toMap(),
            names = namesMap.toMap(),
            tracks = tracksMap.toMap(),
            albums = albumsMap.toMap(),
            artists = artistsMap.toMap(),
            reviews = reviewsMap.toMap()
        )
        val model = ModelEngine.buildModel(raw)
        val statsAll = ModelEngine.computeStats(model, "all")
        val freshCache = ConcurrentHashMap<String, PeriodStats>()
        freshCache["all"] = statsAll
        periodCachePair = model to freshCache
        _state.update { cur ->
            cur.copy(
                userEmail = email,
                model = model,
                statsAll = statsAll,
                reviews = raw.reviews,
                notes = notesMap.toMap(),
                kv = raw.kv,
                releases = extraReleases ?: cur.releases
            )
        }
    }

    fun statsForPeriod(periodKey: String): PeriodStats {
        val curModel = _state.value.model
        val (cachedModel, cacheMap) = periodCachePair
        if (cachedModel === curModel) {
            return cacheMap.getOrPut(periodKey) { ModelEngine.computeStats(curModel, periodKey) }
        }
        return ModelEngine.computeStats(curModel, periodKey)
    }

    // ==================== FIRESTORE SYNC & OUTBOX ====================

    suspend fun syncAll(runMatcher: Boolean = true) = withContext(Dispatchers.IO) {
        if (firebase.currentSession() == null) return@withContext
        val startEpoch = sessionEpoch.get()
        syncMutex.withLock {
            if (sessionEpoch.get() != startEpoch || firebase.currentSession() == null) return@withLock
            _state.update { it.copy(syncing = true, error = null) }
            try {
                flushOutbox()
                pullAllFromFirestore()
                if (sessionEpoch.get() != startEpoch) return@withLock
                rebuildModel()
                // Sync ListenBrainz if configured (guarded by lbSyncMutex so boot & 15s poll never race!)
                val lbCfg = _state.value.listenBrainzConfig
                if (lbCfg.user.isNotBlank()) {
                    lbSyncMutex.withLock {
                        if (sessionEpoch.get() == startEpoch) {
                            try {
                                syncListenBrainz(lbCfg, maxPages = 15)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (err: Exception) {
                                runCatching {
                                    putKv(
                                        "lb.status",
                                        json.encodeToString(
                                            app.solco.music.data.model.ListenBrainzSyncStatus(
                                                ok = false, at = System.currentTimeMillis(), added = 0, error = err.message
                                            )
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
                // Sync Last.fm if configured (isolated so a Last.fm server outage never breaks Solco sync!)
                val lfmCfg = _state.value.lastFmConfig
                if (lfmCfg.user.isNotBlank() && lfmCfg.key.isNotBlank() && sessionEpoch.get() == startEpoch) {
                    try {
                        syncLastFm(lfmCfg)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (err: Exception) {
                        runCatching {
                            putKv(
                                "lfm.status",
                                json.encodeToString(
                                    LastFmSyncStatus(ok = false, at = System.currentTimeMillis(), added = 0, done = false, error = err.message)
                                )
                            )
                        }
                    }
                }
                if (sessionEpoch.get() == startEpoch) {
                    _state.update { it.copy(lastSyncMs = System.currentTimeMillis(), error = null) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (sessionEpoch.get() == startEpoch) {
                    _state.update { it.copy(error = e.message ?: "Errore sincronizzazione") }
                }
            } finally {
                _state.update { it.copy(syncing = false) }
            }
        }
        if (runMatcher && sessionEpoch.get() == startEpoch) {
            runSmartMatcher(maxItems = 150)
        }
    }

    /**
     * Lightweight automatic refresh of ListenBrainz (instant, never blocked by Last.fm or Firestore!)
     * plus local direct MediaSession scrobbles & immediate track matching for any brand-new listens.
     */
    suspend fun syncLastFmQuick() = withContext(Dispatchers.IO) {
        if (_state.value.phase != "ready") return@withContext
        val startEpoch = sessionEpoch.get()
        // Always pick up any direct scrobbles OR background-synced ListenBrainz chunks written to Room!
        ingestLocalScrobblesFromDb(runMatcher = false, flushCloud = false)

        if (firebase.currentSession() == null || sessionEpoch.get() != startEpoch) return@withContext
        val lbCfg = _state.value.listenBrainzConfig
        val lfmCfg = _state.value.lastFmConfig
        val hasLb = lbCfg.user.isNotBlank()
        val hasLfm = lfmCfg.user.isNotBlank() && lfmCfg.key.isNotBlank()

        var lbAddedAny = false
        if (hasLb && lbSyncMutex.tryLock()) {
            try {
                val beforeUnresolved = _state.value.model.unresolved.size
                try {
                    syncListenBrainz(lbCfg, maxPages = 2)
                    if (sessionEpoch.get() == startEpoch) {
                        _state.update { it.copy(lastSyncMs = System.currentTimeMillis()) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Silent background poll retry
                }
                if (_state.value.model.unresolved.size > beforeUnresolved) {
                    lbAddedAny = true
                }
            } finally {
                lbSyncMutex.unlock()
            }
            if (lbAddedAny || _state.value.model.unresolved.isNotEmpty()) {
                resolveUnresolvedTracksOnly(maxItems = 80)
            }
        }

        if (hasLfm && syncMutex.tryLock()) {
            var hasNewLfmUnresolved = false
            try {
                val beforeUnresolved = _state.value.model.unresolved.size
                try {
                    syncLastFm(lfmCfg, maxPages = 2)
                    if (sessionEpoch.get() == startEpoch) {
                        _state.update { it.copy(lastSyncMs = System.currentTimeMillis()) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Silent background poll retry
                }
                hasNewLfmUnresolved = _state.value.model.unresolved.size > beforeUnresolved
            } finally {
                syncMutex.unlock()
            }
            if (hasNewLfmUnresolved || _state.value.model.unresolved.isNotEmpty()) {
                resolveUnresolvedTracksOnly(maxItems = 80)
            }
        } else if (!hasLb && _state.value.model.unresolved.isNotEmpty()) {
            resolveUnresolvedTracksOnly(maxItems = 80)
        }
    }

    /**
     * Headless background sync invoked every 15 min by SolcoSyncJobService even while Solco is closed.
     * Pulls new ListenBrainz scrobbles (e.g. from Melo), matches tracks + full featuring artists, and syncs to Firestore.
     */
    suspend fun syncListenBrainzBackground() = withContext(Dispatchers.IO) {
        val session = firebase.currentSession() ?: return@withContext
        if (_state.value.phase != "ready") {
            loadLocalIntoMemory(session)
            _state.update { it.copy(phase = "ready", userEmail = session.email) }
        }
        val lbCfg = _state.value.listenBrainzConfig
        if (lbCfg.user.isBlank()) return@withContext
        lbSyncMutex.withLock {
            try {
                syncListenBrainz(lbCfg, maxPages = 3)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Silent background retry
            }
        }
        if (_state.value.model.unresolved.isNotEmpty()) {
            resolveUnresolvedTracksOnly(maxItems = 60)
        }
        runCatching { flushOutbox() }
    }

    fun updateLocalNowPlaying(np: NowPlaying?) {
        _state.update { it.copy(localNowPlaying = np) }
    }

    /**
     * Reloads any newly recorded direct MediaSession scrobbles OR background-synced ListenBrainz data
     * from Room into memory, rebuilds stats/Home immediately, runs smart matcher, and flushes outbox to Firestore.
     */
    suspend fun ingestLocalScrobblesFromDb(
        runMatcher: Boolean = true,
        flushCloud: Boolean = true
    ) = withContext(Dispatchers.IO) {
        if (_state.value.phase != "ready") return@withContext
        var changed = false
        for (ne in dao.getAllNames()) {
            val cur = namesMap[ne.id]
            if (cur == null || ne.u > cur.u || (ne.tid != null && cur.tid == null)) {
                namesMap[ne.id] = ne.toRecord()
                changed = true
            }
        }
        for (te in dao.getAllTracks()) {
            val cur = tracksMap[te.id]
            if (cur == null || te.u > cur.u) {
                tracksMap[te.id] = te.toRecord()
                changed = true
            }
        }
        for (ae in dao.getAllAlbums()) {
            val cur = albumsMap[ae.id]
            if (cur == null || ae.u > cur.u) {
                albumsMap[ae.id] = ae.toRecord()
                changed = true
            }
        }
        for (ar in dao.getAllArtists()) {
            val cur = artistsMap[ar.id]
            if (cur == null || ar.u > cur.u) {
                artistsMap[ar.id] = ar.toRecord()
                changed = true
            }
        }
        for (kv in dao.getAllKv()) {
            val cur = kvMap[kv.k]
            if (cur == null || kv.u > cur.u) {
                kvMap[kv.k] = kv.toRecord()
                changed = true
            }
        }
        for (ce in dao.getAllChunks()) {
            if (ce.src == "loc" || ce.id.startsWith("loc:") || ce.src == "lb" || ce.id.startsWith("lb:")) {
                val cur = chunksMap[ce.id]
                if (cur == null || ce.u > cur.u || (ce.u == cur.u && ce.n > cur.n)) {
                    chunksMap[ce.id] = ce.toRecord()
                    changed = true
                }
            }
        }
        if (changed) {
            rebuildModel()
            _state.update { it.copy(lastSyncMs = System.currentTimeMillis()) }
        }
        if (runMatcher && (changed || _state.value.model.unresolved.isNotEmpty())) {
            resolveUnresolvedTracksOnly(maxItems = 120)
        }
        if (flushCloud && firebase.currentSession() != null) {
            runCatching { flushOutbox() }
        }
    }

    private suspend fun flushOutbox() = outboxMutex.withLock {
        val pending = dao.getOutbox()
        for (op in pending) {
            val map = runCatching { jsonStringToAnyMap(op.payloadJson) }.getOrNull()
            if (map == null) {
                // Corrupt payload: remove so it never blocks the queue forever
                dao.deleteOutboxIfNotNewer(op.opKey, op.createdAt)
                continue
            }
            try {
                firebase.setDocument(op.collection, op.docId, map)
                dao.deleteOutboxIfNotNewer(op.opKey, op.createdAt)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep op in outbox for retry, but don't block other independent ops
            }
        }
    }

    private fun mergeChunkDataJson(src: String, localJson: String?, remoteJson: String): Pair<String, Int> {
        if (localJson.isNullOrBlank() || src == "man") {
            val remoteCount = runCatching { (json.parseToJsonElement(remoteJson) as? JsonArray)?.size ?: 0 }.getOrDefault(0)
            return remoteJson to remoteCount
        }
        return runCatching {
            val localArr = json.parseToJsonElement(localJson) as? JsonArray ?: return remoteJson to 0
            val remoteArr = json.parseToJsonElement(remoteJson) as? JsonArray ?: return localJson to localArr.size
            if (src == "sp") {
                val seen = HashSet<String>()
                val merged = mutableListOf<Triple<Long, Long, String>>()
                fun addAll(arr: JsonArray) {
                    for (el in arr) {
                        val row = el as? JsonArray ?: continue
                        val ts = row.getOrNull(0)?.jsonPrimitive?.longOrNull ?: continue
                        val ms = row.getOrNull(1)?.jsonPrimitive?.longOrNull ?: 0L
                        val ref = row.getOrNull(2)?.jsonPrimitive?.contentOrNull ?: continue
                        if (seen.add("$ts|$ms|$ref")) merged.add(Triple(ts, ms, ref))
                    }
                }
                addAll(remoteArr)
                addAll(localArr)
                merged.sortBy { it.first }
                val outStr = buildJsonArray {
                    for ((ts, ms, ref) in merged) {
                        add(buildJsonArray { add(JsonPrimitive(ts)); add(JsonPrimitive(ms)); add(JsonPrimitive(ref)) })
                    }
                }.toString()
                outStr to merged.size
            } else {
                val seen = HashSet<String>()
                val merged = mutableListOf<Pair<Long, String>>()
                fun addAll(arr: JsonArray) {
                    for (el in arr) {
                        val row = el as? JsonArray ?: continue
                        val ts = row.getOrNull(0)?.jsonPrimitive?.longOrNull ?: continue
                        val nid = row.getOrNull(1)?.jsonPrimitive?.contentOrNull ?: continue
                        if (seen.add("$ts:$nid")) merged.add(ts to nid)
                    }
                }
                addAll(remoteArr)
                addAll(localArr)
                merged.sortBy { it.first }
                val outStr = buildJsonArray {
                    for ((ts, nid) in merged) {
                        add(buildJsonArray { add(JsonPrimitive(ts)); add(JsonPrimitive(nid)) })
                    }
                }.toString()
                outStr to merged.size
            }
        }.getOrElse {
            val cnt = runCatching { (json.parseToJsonElement(remoteJson) as? JsonArray)?.size ?: 0 }.getOrDefault(0)
            remoteJson to cnt
        }
    }

    private suspend fun pullAllFromFirestore() {
        val pendingOutboxKeys = dao.getOutbox().map { it.opKey }.toHashSet()
        for (col in ALL_COLLECTIONS) {
            val cursorKey = "cursor:$col"
            val sinceMs = dao.getMeta(cursorKey)?.toLongOrNull() ?: 0L
            val docs = firebase.fetchCollectionSince(col, sinceMs)
            if (docs.isEmpty()) continue
            var maxU = sinceMs
            when (col) {
                "kv" -> {
                    val list = docs.mapNotNull { d ->
                        val k = (d["k"] as? String) ?: (d["_docId"] as? String) ?: return@mapNotNull null
                        val u = (d["u"] as? Number)?.toLong() ?: 0L
                        if (u > maxU) maxU = u
                        if ("kv:$k" in pendingOutboxKeys) return@mapNotNull null
                        val vStr = anyToJsonString(d["v"])
                        KvEntity(k, vStr, u).also { kvMap[k] = it.toRecord() }
                    }
                    if (list.isNotEmpty()) dao.upsertKv(list)
                }
                "chunks" -> {
                    val list = docs.mapNotNull { d ->
                        val id = (d["id"] as? String) ?: (d["_docId"] as? String) ?: return@mapNotNull null
                        val u = (d["u"] as? Number)?.toLong() ?: 0L
                        if (u > maxU) maxU = u
                        if ("chunks:$id" in pendingOutboxKeys) return@mapNotNull null
                        val src = (d["src"] as? String) ?: when {
                            id.startsWith("sp") -> "sp"
                            id.startsWith("man:") -> "man"
                            id.startsWith("loc:") -> "loc"
                            id.startsWith("lb:") -> "lb"
                            else -> "lfm"
                        }
                        val remoteDataStr = (d["data"] as? String) ?: anyToJsonString(d["data"])
                        val localDataStr = chunksMap[id]?.dataJson
                        val (mergedData, mergedN) = mergeChunkDataJson(src, localDataStr, remoteDataStr)
                        val n = if (mergedN > 0) mergedN else (d["n"] as? Number)?.toInt() ?: 0
                        ChunkEntity(id, src, mergedData, n, u).also { chunksMap[id] = it.toRecord() }
                    }
                    if (list.isNotEmpty()) dao.upsertChunks(list)
                }
                "names" -> {
                    val list = docs.mapNotNull { d ->
                        val id = (d["id"] as? String) ?: (d["_docId"] as? String) ?: return@mapNotNull null
                        val u = (d["u"] as? Number)?.toLong() ?: 0L
                        if (u > maxU) maxU = u
                        if ("names:$id" in pendingOutboxKeys) return@mapNotNull null
                        NameEntity(
                            id = id,
                            k = (d["k"] as? String).orEmpty(),
                            artist = (d["artist"] as? String).orEmpty(),
                            track = (d["track"] as? String).orEmpty(),
                            album = (d["album"] as? String).orEmpty(),
                            tid = d["tid"] as? String,
                            st = (d["st"] as? String) ?: "new",
                            tries = (d["tries"] as? Number)?.toInt() ?: 0,
                            nt = (d["nt"] as? Number)?.toLong() ?: 0L,
                            u = u
                        ).also { namesMap[id] = it.toRecord() }
                    }
                    if (list.isNotEmpty()) dao.upsertNames(list)
                }
                "tracks" -> {
                    val list = docs.mapNotNull { d ->
                        val id = (d["id"] as? String) ?: (d["_docId"] as? String) ?: return@mapNotNull null
                        val u = (d["u"] as? Number)?.toLong() ?: 0L
                        if (u > maxU) maxU = u
                        if ("tracks:$id" in pendingOutboxKeys) return@mapNotNull null
                        val artistsStr = ((d["artists"] as? String) ?: d["artists"]?.let(::anyToJsonString))
                            ?.takeIf { it.isNotBlank() && it != "null" } ?: "[]"
                        val hintStr = (d["hint"] as? String) ?: d["hint"]?.let(::anyToJsonString)
                        TrackEntity(
                            id = id,
                            name = (d["name"] as? String) ?: "?",
                            album = d["album"] as? String,
                            dur = (d["dur"] as? Number)?.toLong() ?: 0L,
                            isrc = d["isrc"] as? String,
                            artistsJson = artistsStr,
                            hintJson = hintStr,
                            st = (d["st"] as? String) ?: "stub",
                            disc = (d["disc"] as? Number)?.toInt() ?: 1,
                            num = (d["num"] as? Number)?.toInt() ?: 0,
                            tries = (d["tries"] as? Number)?.toInt() ?: 0,
                            u = u
                        ).also { tracksMap[id] = it.toRecord() }
                    }
                    if (list.isNotEmpty()) dao.upsertTracks(list)
                }
                "albums" -> {
                    val list = docs.mapNotNull { d ->
                        val id = (d["id"] as? String) ?: (d["_docId"] as? String) ?: return@mapNotNull null
                        val u = (d["u"] as? Number)?.toLong() ?: 0L
                        if (u > maxU) maxU = u
                        if ("albums:$id" in pendingOutboxKeys) return@mapNotNull null
                        val artistsStr = ((d["artists"] as? String) ?: d["artists"]?.let(::anyToJsonString))
                            ?.takeIf { it.isNotBlank() && it != "null" } ?: "[]"
                        val tracksStr = ((d["tracks"] as? String) ?: d["tracks"]?.let(::anyToJsonString))
                            ?.takeIf { it.isNotBlank() && it != "null" } ?: "[]"
                        AlbumEntity(
                            id = id,
                            name = (d["name"] as? String) ?: "…",
                            type = (d["type"] as? String).orEmpty(),
                            total = (d["total"] as? Number)?.toInt(),
                            date = (d["date"] as? String).orEmpty(),
                            img = d["img"] as? String,
                            artistsJson = artistsStr,
                            tracksJson = tracksStr,
                            st = (d["st"] as? String) ?: "stub",
                            tries = (d["tries"] as? Number)?.toInt() ?: 0,
                            u = u
                        ).also { albumsMap[id] = it.toRecord() }
                    }
                    if (list.isNotEmpty()) dao.upsertAlbums(list)
                }
                "artists" -> {
                    val list = docs.mapNotNull { d ->
                        val id = (d["id"] as? String) ?: (d["_docId"] as? String) ?: return@mapNotNull null
                        val u = (d["u"] as? Number)?.toLong() ?: 0L
                        if (u > maxU) maxU = u
                        if ("artists:$id" in pendingOutboxKeys) return@mapNotNull null
                        ArtistEntity(
                            id = id,
                            name = (d["name"] as? String) ?: "…",
                            img = d["img"] as? String,
                            st = (d["st"] as? String) ?: "stub",
                            tries = (d["tries"] as? Number)?.toInt() ?: 0,
                            u = u
                        ).also { artistsMap[id] = it.toRecord() }
                    }
                    if (list.isNotEmpty()) dao.upsertArtists(list)
                }
                "notes" -> {
                    val list = docs.mapNotNull { d ->
                        val id = (d["id"] as? String) ?: (d["_docId"] as? String) ?: return@mapNotNull null
                        val u = (d["u"] as? Number)?.toLong() ?: 0L
                        if (u > maxU) maxU = u
                        if ("notes:$id" in pendingOutboxKeys) return@mapNotNull null
                        NoteEntity(
                            id = id,
                            et = (d["et"] as? String).orEmpty(),
                            eid = (d["eid"] as? String).orEmpty(),
                            text = (d["text"] as? String).orEmpty(),
                            del = (d["del"] as? Number)?.toInt() ?: 0,
                            u = u
                        ).also { notesMap[id] = it.toRecord() }
                    }
                    if (list.isNotEmpty()) dao.upsertNotes(list)
                }
                "reviews" -> {
                    val list = docs.mapNotNull { d ->
                        val id = (d["id"] as? String) ?: (d["_docId"] as? String) ?: return@mapNotNull null
                        val u = (d["u"] as? Number)?.toLong() ?: 0L
                        if (u > maxU) maxU = u
                        if ("reviews:$id" in pendingOutboxKeys) return@mapNotNull null
                        val tracksStr = (d["tracks"] as? String) ?: d["tracks"]?.let(::anyToJsonString)
                        ReviewEntity(
                            id = id,
                            et = (d["et"] as? String).orEmpty(),
                            eid = (d["eid"] as? String).orEmpty(),
                            rating = (d["rating"] as? Number)?.toDouble(),
                            mood = (d["mood"] as? Number)?.toInt(),
                            text = (d["text"] as? String).orEmpty(),
                            day = (d["day"] as? String).orEmpty(),
                            tracksJson = tracksStr,
                            created = (d["created"] as? Number)?.toLong() ?: 0L,
                            del = (d["del"] as? Number)?.toInt() ?: 0,
                            u = u
                        ).also { reviewsMap[id] = it.toRecord() }
                    }
                    if (list.isNotEmpty()) dao.upsertReviews(list)
                }
            }
            if (maxU > sinceMs) {
                dao.putMeta(SyncMetaEntity(cursorKey, maxU.toString()))
            }
        }
    }

    private suspend fun writeAndSync(collection: String, docId: String, firestoreFields: Map<String, Any?>) {
        val opKey = "$collection:$docId"
        val createdAt = System.currentTimeMillis()
        val payloadJson = anyMapToJsonString(firestoreFields)
        dao.enqueueOutbox(OutboxEntity(opKey, collection, docId, payloadJson, createdAt))
        try {
            firebase.setDocument(collection, docId, firestoreFields)
            dao.deleteOutboxIfNotNewer(opKey, createdAt)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Kept in outbox for retry on next sync
        }
    }

    private suspend fun batchWriteAndSync(
        collection: String,
        docs: List<Pair<String, Map<String, Any?>>>
    ) {
        if (docs.isEmpty()) return
        try {
            firebase.batchSetDocuments(collection, docs)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Enqueue every doc in outbox so failed batch uploads are never silently lost!
            val now = System.currentTimeMillis()
            for ((docId, fields) in docs) {
                val opKey = "$collection:$docId"
                dao.enqueueOutbox(OutboxEntity(opKey, collection, docId, anyMapToJsonString(fields), now))
            }
        }
    }

    // ==================== USER WRITE OPERATIONS ====================

    suspend fun putKv(key: String, valueJson: String) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val ent = KvEntity(key, valueJson, now)
        kvMap[key] = ent.toRecord()
        dao.upsertKv(listOf(ent))
        if (key == "merge" || key == "albums.discOff") {
            rebuildModel()
        } else {
            _state.update { it.copy(kv = kvMap.toMap()) }
        }
        writeAndSync("kv", key, mapOf("k" to key, "v" to valueJson))
    }

    suspend fun setShowCalculatedAlbumScore(show: Boolean) {
        putKv("ui.albumScore", if (show) "true" else "false")
    }

    suspend fun saveLastFmConfig(user: String, key: String): LastFmProfile = withContext(Dispatchers.IO) {
        val prevUser = _state.value.lastFmConfig.user.trim().ifBlank { _state.value.lastFmProfile?.name.orEmpty().trim() }
        val cfg = LastFmConfig(user.trim(), key.trim())
        val profile = musicApi.getLastFmProfile(cfg)
        putKv("cfg.lastfm", json.encodeToString(cfg))
        putKv("lfm.profile", json.encodeToString(profile))
        if (prevUser.isNotBlank() && !prevUser.equals(cfg.user, ignoreCase = true)) {
            putKv("lfm.state", json.encodeToString(LastFmState(0L)))
        }
        profile
    }

    suspend fun disconnectLastFm() = withContext(Dispatchers.IO) {
        putKv("cfg.lastfm", json.encodeToString(LastFmConfig("", "")))
        putKv("lfm.now", "null")
    }

    suspend fun saveListenBrainzConfig(user: String, token: String): app.solco.music.data.model.ListenBrainzProfile =
        withContext(Dispatchers.IO) {
            val prevUser = _state.value.listenBrainzConfig.user.trim()
                .ifBlank { _state.value.listenBrainzProfile?.name.orEmpty().trim() }
            val cfg = app.solco.music.data.model.ListenBrainzConfig(user.trim(), token.trim())
            val profile = musicApi.getListenBrainzProfile(cfg)
            putKv("cfg.lb", json.encodeToString(cfg))
            putKv("lb.profile", json.encodeToString(profile))
            if (prevUser.isNotBlank() && !prevUser.equals(cfg.user, ignoreCase = true)) {
                putKv("lb.state", json.encodeToString(app.solco.music.data.model.ListenBrainzState(0L)))
            }
            app.solco.music.service.SolcoSyncJobService.schedule(context)
            profile
        }

    suspend fun disconnectListenBrainz() = withContext(Dispatchers.IO) {
        putKv("cfg.lb", json.encodeToString(app.solco.music.data.model.ListenBrainzConfig("", "")))
        putKv("lb.now", "null")
    }

    suspend fun saveSpotifyConfig(id: String, secret: String): String? = withContext(Dispatchers.IO) {
        val cfg = SpotifyConfig(id.trim(), secret.trim())
        if (cfg.id.isNotBlank() && cfg.secret.isNotBlank()) {
            val err = musicApi.testSpotify(cfg)
            if (err != null) return@withContext err
        }
        putKv("cfg.spotify", json.encodeToString(cfg))
        null
    }

    suspend fun saveGoalsConfig(goals: GoalsConfig) {
        putKv("goals", json.encodeToString(goals))
    }

    suspend fun toggleGoalsPause() = withContext(Dispatchers.IO) {
        userWriteMutex.withLock {
            val cur = _state.value.goalsConfig
            val now = System.currentTimeMillis()
            val openIdx = cur.pauses.indexOfLast { it.to == null }
            val updated = if (openIdx >= 0) {
                cur.pauses.toMutableList().apply { this[openIdx] = this[openIdx].copy(to = now) }
            } else {
                cur.pauses + GoalPause(from = now, to = null)
            }
            saveGoalsConfig(cur.copy(pauses = updated))
        }
    }

    suspend fun saveReview(
        entityType: String,
        entityId: String,
        rating: Double?,
        mood: Int?,
        text: String,
        day: String,
        tracks: Map<String, TrackReviewEntry>
    ) = withContext(Dispatchers.IO) {
        val id = "$entityType:$entityId"
        val existing = reviewsMap[id]
        val created = if (existing != null && existing.del == 0 && existing.created > 0L) existing.created else System.currentTimeMillis()
        val tracksJson = RatingEngine.encodeTrackReviews(tracks)
        val now = System.currentTimeMillis()
        val ent = ReviewEntity(id, entityType, entityId, rating, mood, text, day, tracksJson, created, 0, now)
        reviewsMap[id] = ent.toRecord()
        dao.upsertReviews(listOf(ent))
        _state.update { it.copy(reviews = reviewsMap.toMap()) }
        writeAndSync(
            "reviews",
            id,
            mapOf(
                "id" to id,
                "et" to entityType,
                "eid" to entityId,
                "rating" to rating,
                "mood" to mood,
                "text" to text,
                "day" to day,
                "tracks" to tracksJson,
                "created" to created,
                "del" to 0
            )
        )
    }

    suspend fun deleteReview(id: String) = withContext(Dispatchers.IO) {
        val existing = reviewsMap[id] ?: return@withContext
        val now = System.currentTimeMillis()
        val ent = ReviewEntity(
            existing.id, existing.et, existing.eid, existing.rating, existing.mood,
            existing.text, existing.day, existing.tracksJson, existing.created, 1, now
        )
        reviewsMap[id] = ent.toRecord()
        dao.upsertReviews(listOf(ent))
        _state.update { it.copy(reviews = reviewsMap.toMap()) }
        writeAndSync(
            "reviews",
            id,
            mapOf(
                "id" to existing.id,
                "et" to existing.et,
                "eid" to existing.eid,
                "rating" to existing.rating,
                "mood" to existing.mood,
                "text" to existing.text,
                "day" to existing.day,
                "tracks" to existing.tracksJson,
                "created" to existing.created,
                "del" to 1
            )
        )
    }

    suspend fun saveNote(entityType: String, entityId: String, text: String) = withContext(Dispatchers.IO) {
        val id = "$entityType:$entityId"
        val del = if (text.isBlank()) 1 else 0
        val ent = NoteEntity(id, entityType, entityId, text, del, System.currentTimeMillis())
        notesMap[id] = ent.toRecord()
        dao.upsertNotes(listOf(ent))
        _state.update { it.copy(notes = notesMap.toMap()) }
        writeAndSync(
            "notes",
            id,
            mapOf("id" to id, "et" to entityType, "eid" to entityId, "text" to text, "del" to del)
        )
    }

    suspend fun toggleDiscOff(albumId: String, discNum: Int) = withContext(Dispatchers.IO) {
        userWriteMutex.withLock {
            val cur = kvMap["albums.discOff"]?.vJson?.let {
                runCatching { json.decodeFromString<Map<String, List<Int>>>(it) }.getOrNull()
            }?.toMutableMap() ?: mutableMapOf()
            val list = cur[albumId]?.toMutableList() ?: mutableListOf()
            if (discNum in list) list.remove(discNum) else list.add(discNum)
            if (list.isEmpty()) cur.remove(albumId) else cur[albumId] = list.sorted()
            putKv("albums.discOff", json.encodeToString(cur))
        }
    }

    suspend fun setTopTier(kind: String, entityId: String, tier: Int?) = withContext(Dispatchers.IO) {
        userWriteMutex.withLock {
            val cur = _state.value.topMap.mapValues { it.value.toMutableMap() }.toMutableMap()
            val map = cur.getOrPut(kind) { mutableMapOf() }
            if (tier == null) map.remove(entityId) else map[entityId] = tier
            putKv("top", json.encodeToString(cur))
        }
    }

    suspend fun saveTournament(tournament: UwuTournament) {
        putKv("uwu:${tournament.id}", json.encodeToString(tournament))
    }

    suspend fun deleteTournament(id: String) {
        putKv("uwu:$id", "null")
    }

    suspend fun toggleSavedRelease(item: ReleaseItem) = withContext(Dispatchers.IO) {
        userWriteMutex.withLock {
            val cur = _state.value.savedReleases
            val exists = cur.any { it.id == item.id }
            val updated = if (exists) cur.filterNot { it.id == item.id }
            else listOf(item.copy(savedAt = System.currentTimeMillis())) + cur
            putKv("releases.saved", json.encodeToString(updated))
        }
    }

    suspend fun ignoreUnresolvedName(nameId: String) = withContext(Dispatchers.IO) {
        val nr = namesMap[nameId] ?: return@withContext
        val updated = nr.copy(st = "ign", u = System.currentTimeMillis())
        namesMap[nameId] = updated
        dao.upsertNames(listOf(NameEntity(updated.id, updated.k, updated.artist, updated.track, updated.album, updated.tid, updated.st, updated.tries, updated.nt, updated.u)))
        rebuildModel()
        writeAndSync(
            "names",
            updated.id,
            mapOf(
                "id" to updated.id, "k" to updated.k, "artist" to updated.artist,
                "track" to updated.track, "album" to updated.album, "tid" to updated.tid,
                "st" to "ign", "tries" to updated.tries, "nt" to updated.nt
            )
        )
    }

    suspend fun manualLinkUnresolved(nameId: String, match: MatchedTrackResult) = withContext(Dispatchers.IO) {
        persistMatchedTrackAndAlbum(match)
        val nr = namesMap[nameId] ?: return@withContext
        val updated = nr.copy(tid = match.trackId, st = "ok", u = System.currentTimeMillis())
        namesMap[nameId] = updated
        dao.upsertNames(listOf(NameEntity(updated.id, updated.k, updated.artist, updated.track, updated.album, updated.tid, updated.st, updated.tries, updated.nt, updated.u)))
        rebuildModel()
        writeAndSync(
            "names",
            updated.id,
            mapOf(
                "id" to updated.id, "k" to updated.k, "artist" to updated.artist,
                "track" to updated.track, "album" to updated.album, "tid" to updated.tid,
                "st" to "ok", "tries" to updated.tries, "nt" to updated.nt
            )
        )
    }

    /**
     * Links an unresolved scrobble (`NameRecord`) directly to an already-linked song in the user's library
     * (Spotify, Deezer, or custom local track) with zero network search required.
     */
    suspend fun linkUnresolvedToExistingSong(nameId: String, targetSongId: String): Boolean = withContext(Dispatchers.IO) {
        userWriteMutex.withLock {
            val nr = namesMap[nameId] ?: return@withLock false
            val model = _state.value.model
            val targetCanon = model.songOf[targetSongId] ?: targetSongId
            val targetSong = model.songs[targetCanon]
            val targetTrackId = targetSong?.versions?.firstOrNull { it !in model.absorbedTracks }
                ?: targetSong?.versions?.firstOrNull()
                ?: targetSongId.takeIf { tracksMap.containsKey(it) || model.tracks.containsKey(it) }
                ?: return@withLock false

            val updated = nr.copy(tid = targetTrackId, st = "ok", u = System.currentTimeMillis())
            namesMap[nameId] = updated
            dao.upsertNames(
                listOf(
                    NameEntity(
                        updated.id, updated.k, updated.artist, updated.track, updated.album,
                        updated.tid, updated.st, updated.tries, updated.nt, updated.u
                    )
                )
            )
            rebuildModel()
            writeAndSync(
                "names",
                updated.id,
                mapOf(
                    "id" to updated.id, "k" to updated.k, "artist" to updated.artist,
                    "track" to updated.track, "album" to updated.album, "tid" to updated.tid,
                    "st" to "ok", "tries" to updated.tries, "nt" to updated.nt
                )
            )
            true
        }
    }

    /**
     * Links (merges) an already-linked song into another already-linked target song via `kv["merge"]`.
     * Target keeps its canonical identity, title, cover, artists, and album while absorbing all plays
     * from source (fully reversible via [unlinkMergedTrack]).
     */
    suspend fun linkExistingSongToSong(sourceSongId: String, targetSongId: String): Boolean = withContext(Dispatchers.IO) {
        userWriteMutex.withLock {
            val model = _state.value.model
            val srcCanon = model.songOf[sourceSongId] ?: sourceSongId
            val tgtCanon = model.songOf[targetSongId] ?: targetSongId
            if (srcCanon == tgtCanon) return@withLock false

            val srcSong = model.songs[srcCanon]
            val tgtSong = model.songs[tgtCanon]
            val sourceTrackId = srcSong?.versions?.firstOrNull { it !in model.absorbedTracks }
                ?: srcSong?.versions?.firstOrNull()
                ?: sourceSongId.takeIf { tracksMap.containsKey(it) || model.tracks.containsKey(it) }
                ?: return@withLock false
            val targetTrackId = tgtSong?.versions?.firstOrNull { it !in model.absorbedTracks }
                ?: tgtSong?.versions?.firstOrNull()
                ?: targetSongId.takeIf { tracksMap.containsKey(it) || model.tracks.containsKey(it) }
                ?: return@withLock false
            if (sourceTrackId == targetTrackId) return@withLock false

            val srcVersions = srcSong?.versions?.toSet() ?: setOf(sourceTrackId)
            val currentCfg = kvMap["merge"]?.vJson?.let {
                runCatching { json.decodeFromString<MergeConfig>(it) }.getOrNull()
            } ?: MergeConfig()

            // Flatten existing chains so if A -> Source existed, it becomes A -> Target (no chains or cycles)
            val newJoins = mutableListOf<List<String>>()
            val seenPairs = HashSet<Pair<String, String>>()
            for (pair in currentCfg.join) {
                if (pair.size < 2) continue
                val rawTgt = pair[0]
                val rawSrc = pair[1]
                val remappedTgt = if (rawTgt in srcVersions) targetTrackId else rawTgt
                if (remappedTgt == rawSrc) continue
                if (remappedTgt == sourceTrackId && rawSrc == targetTrackId) continue
                if (seenPairs.add(remappedTgt to rawSrc)) {
                    newJoins.add(listOf(remappedTgt, rawSrc))
                }
            }
            if (seenPairs.add(targetTrackId to sourceTrackId)) {
                newJoins.add(listOf(targetTrackId, sourceTrackId))
            }
            val newSplits = currentCfg.split.filterNot { it == sourceTrackId || it == targetTrackId }
            val updatedCfg = MergeConfig(join = newJoins, split = newSplits)
            putKv("merge", json.encodeToString(updatedCfg))
            true
        }
    }

    /**
     * Reverts a manual song merge `[targetTrackId, sourceTrackId]` in `kv["merge"]`.
     */
    suspend fun unlinkMergedTrack(targetTrackId: String, sourceTrackId: String): Boolean = withContext(Dispatchers.IO) {
        userWriteMutex.withLock {
            val currentCfg = kvMap["merge"]?.vJson?.let {
                runCatching { json.decodeFromString<MergeConfig>(it) }.getOrNull()
            } ?: MergeConfig()
            val remaining = currentCfg.join.filterNot { pair ->
                pair.size >= 2 && (
                    (pair[0] == targetTrackId && pair[1] == sourceTrackId) ||
                        (pair[0] == sourceTrackId && pair[1] == targetTrackId)
                    )
            }
            if (remaining.size == currentCfg.join.size) return@withLock false
            val updatedCfg = currentCfg.copy(join = remaining)
            putKv("merge", json.encodeToString(updatedCfg))
            true
        }
    }

    /**
     * Resolves an input artist string (including multiple comma-separated featuring artists)
     * against canonical artists already in the library so plays & hours merge seamlessly
     * onto the real Spotify/Deezer artist profiles with zero duplicates.
     */
    private fun resolveCustomArtistsToCanonical(artistsInput: String): List<Pair<String, String>> {
        val names = TextNormalizer.splitArtistString(artistsInput)
        if (names.isEmpty()) return emptyList()
        val modelArtists = _state.value.model.artists.values
        val byNorm = HashMap<String, ResolvedArtist>()
        for (a in modelArtists.sortedWith(
            compareByDescending<ResolvedArtist> { TextNormalizer.isSpotifyId(it.id) }
                .thenByDescending { it.id.startsWith("dz:") }
                .thenByDescending { !it.img.isNullOrBlank() }
        )) {
            val k = TextNormalizer.norm(a.name)
            if (k.isNotEmpty()) byNorm.putIfAbsent(k, a)
        }
        return names.map { rawName ->
            val hit = byNorm[TextNormalizer.norm(rawName)]
            if (hit != null) hit.id to hit.name
            else TextNormalizer.syntheticArtistId(rawName) to rawName
        }.distinctBy { it.first }
    }

    private suspend fun upsertCustomLocalTrackAndOptionalAlbum(
        trackId: String,
        cleanTitle: String,
        resolvedArtists: List<Pair<String, String>>,
        cleanAlbum: String,
        durationMs: Long
    ) {
        val now = System.currentTimeMillis()
        val dur = durationMs.coerceIn(30_000L, 60L * 60_000L)
        val model = _state.value.model
        val prevAlbumId = tracksMap[trackId]?.album?.takeIf { it.isNotBlank() }
        val syncOps = mutableListOf<Triple<String, String, Map<String, Any?>>>()

        // Ensure synthetic artists exist in Room/Firestore if brand new
        for ((aid, aname) in resolvedArtists) {
            if (!artistsMap.containsKey(aid) && aid.startsWith("n:")) {
                val ae = ArtistEntity(aid, aname, null, "ok", 0, now)
                artistsMap[aid] = ae.toRecord()
                dao.upsertArtists(listOf(ae))
                syncOps.add(Triple("artists", aid, mapOf("id" to aid, "name" to aname, "img" to null, "st" to "ok", "tries" to 0)))
            }
        }

        // Optional album: reuse existing real canonical album (excluding temporary `hint:` albums) with same title + primary artist, or create `loc_al:`
        var targetAlbumId: String? = null
        if (cleanAlbum.isNotBlank()) {
            val normAl = TextNormalizer.cleanAlbumTitle(cleanAlbum)
            val primaryArtId = resolvedArtists.first().first
            val existingAlbum = model.albums.values
                .filter { it.aliasOf == null && !it.id.startsWith("hint:") }
                .firstOrNull { al ->
                    TextNormalizer.cleanAlbumTitle(al.name) == normAl &&
                        al.artists.any { it.first == primaryArtId }
                }
            if (existingAlbum != null) {
                targetAlbumId = existingAlbum.id
                val curRec = albumsMap[existingAlbum.id]
                if (curRec != null) {
                    val curTracks = runCatching {
                        json.parseToJsonElement(curRec.tracksJson).jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull }
                    }.getOrDefault(emptyList())
                    if (trackId !in curTracks) {
                        val merged = curTracks + trackId
                        val tj = buildJsonArray { merged.forEach { add(JsonPrimitive(it)) } }.toString()
                        val ae = AlbumEntity(
                            curRec.id, curRec.name, curRec.type, maxOf(curRec.total ?: 0, merged.size),
                            curRec.date, curRec.img, curRec.artistsJson, tj, curRec.st, curRec.tries, now
                        )
                        albumsMap[curRec.id] = ae.toRecord()
                        dao.upsertAlbums(listOf(ae))
                        syncOps.add(
                            Triple(
                                "albums", curRec.id,
                                mapOf(
                                    "id" to ae.id, "name" to ae.name, "type" to ae.type, "total" to ae.total,
                                    "date" to ae.date, "img" to ae.img, "artists" to ae.artistsJson,
                                    "tracks" to ae.tracksJson, "st" to ae.st, "tries" to ae.tries
                                )
                            )
                        )
                    }
                }
            } else {
                val alKey = "$normAl|$primaryArtId"
                val alId = "loc_al:${TextNormalizer.nameIdHash(alKey)}"
                targetAlbumId = alId
                val curRec = albumsMap[alId]
                val curTracks = curRec?.tracksJson?.let { tj ->
                    runCatching { json.parseToJsonElement(tj).jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull } }.getOrDefault(emptyList())
                }.orEmpty()
                val merged = if (trackId in curTracks) curTracks else curTracks + trackId
                val tj = buildJsonArray { merged.forEach { add(JsonPrimitive(it)) } }.toString()
                val alArtJson = encodePairs(listOf(resolvedArtists.first()))
                val artistImg = model.artists[primaryArtId]?.img
                val ae = AlbumEntity(
                    alId, cleanAlbum, if (merged.size >= ModelEngine.ALBUM_MIN_TRACKS) "album" else "single", merged.size,
                    curRec?.date.orEmpty(), curRec?.img ?: artistImg, alArtJson, tj, "ok", 0, now
                )
                albumsMap[alId] = ae.toRecord()
                dao.upsertAlbums(listOf(ae))
                syncOps.add(
                    Triple(
                        "albums", alId,
                        mapOf(
                            "id" to ae.id, "name" to ae.name, "type" to ae.type, "total" to ae.total,
                            "date" to ae.date, "img" to ae.img, "artists" to ae.artistsJson,
                            "tracks" to ae.tracksJson, "st" to "ok", "tries" to 0
                        )
                    )
                )
            }
        }

        // If track moved away from a previous album (or album was cleared), remove trackId from old album's tracksJson
        if (prevAlbumId != null && prevAlbumId != targetAlbumId) {
            val oldAl = albumsMap[prevAlbumId]
            if (oldAl != null) {
                val oldTracks = runCatching {
                    json.parseToJsonElement(oldAl.tracksJson).jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull }
                }.getOrDefault(emptyList())
                if (trackId in oldTracks) {
                    val remaining = oldTracks.filterNot { it == trackId }
                    val tj = buildJsonArray { remaining.forEach { add(JsonPrimitive(it)) } }.toString()
                    val newTotal = if (oldAl.id.startsWith("loc_al:")) remaining.size else oldAl.total
                    val newType = if (oldAl.id.startsWith("loc_al:")) {
                        if (remaining.size >= ModelEngine.ALBUM_MIN_TRACKS) "album" else "single"
                    } else oldAl.type
                    val ae = AlbumEntity(
                        oldAl.id, oldAl.name, newType, newTotal, oldAl.date, oldAl.img,
                        oldAl.artistsJson, tj, oldAl.st, oldAl.tries, now
                    )
                    albumsMap[oldAl.id] = ae.toRecord()
                    dao.upsertAlbums(listOf(ae))
                    syncOps.add(
                        Triple(
                            "albums", oldAl.id,
                            mapOf(
                                "id" to ae.id, "name" to ae.name, "type" to ae.type, "total" to ae.total,
                                "date" to ae.date, "img" to ae.img, "artists" to ae.artistsJson,
                                "tracks" to ae.tracksJson, "st" to ae.st, "tries" to ae.tries
                            )
                        )
                    )
                }
            }
        }

        val artistsJson = encodePairs(resolvedArtists)
        val te = TrackEntity(
            id = trackId, name = cleanTitle, album = targetAlbumId, dur = dur, isrc = null,
            artistsJson = artistsJson, hintJson = null, st = "ok", disc = 1, num = 0, tries = 0, u = now
        )
        tracksMap[trackId] = te.toRecord()
        dao.upsertTracks(listOf(te))
        syncOps.add(
            Triple(
                "tracks", trackId,
                mapOf(
                    "id" to trackId, "name" to cleanTitle, "album" to targetAlbumId, "dur" to dur,
                    "isrc" to null, "artists" to artistsJson, "hint" to null, "st" to "ok",
                    "disc" to 1, "num" to 0, "tries" to 0
                )
            )
        )

        rebuildModel()
        for ((col, docId, fields) in syncOps) {
            writeAndSync(col, docId, fields)
        }
    }

    /**
     * Permanently links an unresolved scrobble (e.g. local file / unreleased track played on Melo)
     * as a custom local track linked to real canonical artists (+ all featuring artists!).
     */
    suspend fun linkUnresolvedAsLocalTrack(
        nameId: String,
        title: String,
        artistsInput: String,
        albumName: String = "",
        durationMs: Long = 180_000L
    ): Boolean = withContext(Dispatchers.IO) {
        userWriteMutex.withLock {
            val cleanTitle = title.trim()
            val resolvedArtists = resolveCustomArtistsToCanonical(artistsInput)
            if (cleanTitle.isBlank() || resolvedArtists.isEmpty()) return@withLock false

            val trackKey = "${resolvedArtists.joinToString(",") { it.first }}|${TextNormalizer.norm(cleanTitle)}"
            val trackId = "loc_tr:${TextNormalizer.nameIdHash(trackKey)}"

            val nr = namesMap[nameId]
            val updatedNr = nr?.copy(tid = trackId, st = "ok", u = System.currentTimeMillis())
            if (updatedNr != null) {
                namesMap[nameId] = updatedNr
                dao.upsertNames(listOf(NameEntity(updatedNr.id, updatedNr.k, updatedNr.artist, updatedNr.track, updatedNr.album, updatedNr.tid, updatedNr.st, updatedNr.tries, updatedNr.nt, updatedNr.u)))
            }
            upsertCustomLocalTrackAndOptionalAlbum(trackId, cleanTitle, resolvedArtists, albumName.trim(), durationMs)
            if (updatedNr != null) {
                writeAndSync(
                    "names",
                    updatedNr.id,
                    mapOf(
                        "id" to updatedNr.id, "k" to updatedNr.k, "artist" to updatedNr.artist,
                        "track" to updatedNr.track, "album" to updatedNr.album, "tid" to updatedNr.tid,
                        "st" to "ok", "tries" to updatedNr.tries, "nt" to updatedNr.nt
                    )
                )
            }
            true
        }
    }

    /**
     * Edits metadata (title, artists/feats, optional album, duration) of an existing custom local track (`loc_tr:`).
     */
    suspend fun updateCustomLocalTrack(
        trackId: String,
        title: String,
        artistsInput: String,
        albumName: String = "",
        durationMs: Long = 180_000L
    ): Boolean = withContext(Dispatchers.IO) {
        userWriteMutex.withLock {
            if (!trackId.startsWith("loc_tr:")) return@withLock false
            val cleanTitle = title.trim()
            val resolvedArtists = resolveCustomArtistsToCanonical(artistsInput)
            if (cleanTitle.isBlank() || resolvedArtists.isEmpty()) return@withLock false
            upsertCustomLocalTrackAndOptionalAlbum(trackId, cleanTitle, resolvedArtists, albumName.trim(), durationMs)
            true
        }
    }

    // ==================== MANUAL PLAY LOGGING (e.g. YouTube album reactions!) ====================

    private fun resolveTrackIdAndDurForManual(trackOrSongId: String): Pair<String, Long> {
        val model = _state.value.model
        val tid = if (model.tracks.containsKey(trackOrSongId)) {
            trackOrSongId
        } else {
            val canonSid = model.songOf[trackOrSongId] ?: trackOrSongId
            model.songs[canonSid]?.versions?.firstOrNull() ?: trackOrSongId
        }
        val dur = (model.tracks[tid]?.dur?.takeIf { it > 0L }
            ?: model.songs[model.songOf[tid] ?: tid]?.dur?.takeIf { it > 0L }
            ?: 180_000L)
        return tid to dur
    }

    private suspend fun appendManualChunkRows(rows: List<Triple<Long, Long, String>>) {
        if (rows.isEmpty()) return
        val nowMs = System.currentTimeMillis()
        val byMonth = LinkedHashMap<String, MutableList<Triple<Long, Long, String>>>()
        val fmt = DateTimeFormatter.ofPattern("yyyy-MM")
        for (r in rows) {
            val ym = Instant.ofEpochSecond(r.first).atZone(ZoneId.of("UTC")).format(fmt)
            byMonth.getOrPut(ym) { mutableListOf() }.add(r)
        }
        val toSync = mutableListOf<Pair<String, Map<String, Any?>>>()
        for ((ym, newEntries) in byMonth) {
            val chunkId = "man:$ym"
            val existingArr = chunksMap[chunkId]?.dataJson?.let {
                runCatching { json.parseToJsonElement(it).jsonArray }.getOrNull()
            } ?: JsonArray(emptyList())
            val merged = mutableListOf<Triple<Long, Long, String>>()
            for (el in existingArr) {
                val arr = el as? JsonArray ?: continue
                val ts = arr.getOrNull(0)?.jsonPrimitive?.longOrNull ?: continue
                val ms = arr.getOrNull(1)?.jsonPrimitive?.longOrNull ?: 0L
                val tid = arr.getOrNull(2)?.jsonPrimitive?.contentOrNull ?: continue
                merged.add(Triple(ts, ms, tid))
            }
            merged.addAll(newEntries)
            merged.sortBy { it.first }
            val dataStr = buildJsonArray {
                for ((ts, ms, tid) in merged) {
                    add(buildJsonArray { add(JsonPrimitive(ts)); add(JsonPrimitive(ms)); add(JsonPrimitive(tid)) })
                }
            }.toString()
            val ce = ChunkEntity(chunkId, "man", dataStr, merged.size, nowMs)
            chunksMap[chunkId] = ce.toRecord()
            dao.upsertChunks(listOf(ce))
            toSync.add(chunkId to mapOf("id" to chunkId, "src" to "man", "data" to dataStr, "n" to merged.size))
        }
        rebuildModel()
        for ((chunkId, fields) in toSync) {
            writeAndSync("chunks", chunkId, fields)
        }
    }

    /**
     * Adds `count` manual plays for a single track (using its real duration so hours/minutes count accurately).
     */
    suspend fun addManualTrackPlays(trackOrSongId: String, count: Int = 1): Int = withContext(Dispatchers.IO) {
        userWriteMutex.withLock {
            val safeCount = count.coerceIn(1, 50)
            val (tid, durMs) = resolveTrackIdAndDurForManual(trackOrSongId)
            val nowSec = System.currentTimeMillis() / 1000L
            val stepSec = (durMs / 1000L).coerceIn(30L, 600L)
            val rows = (0 until safeCount).map { i ->
                val ts = nowSec - (safeCount - 1 - i) * stepSec
                Triple(ts, durMs, tid)
            }
            appendManualChunkRows(rows)
            safeCount
        }
    }

    /**
     * Adds 1 manual play for every track in an album (e.g. after watching a full YouTube album reaction!).
     */
    suspend fun addManualAlbumPlays(trackIds: List<String>): Int = withContext(Dispatchers.IO) {
        userWriteMutex.withLock {
            if (trackIds.isEmpty()) return@withLock 0
            val resolved = trackIds.map { resolveTrackIdAndDurForManual(it) }
            val totalDurSec = resolved.sumOf { (it.second / 1000L).coerceAtLeast(30L) }
            var cursorSec = (System.currentTimeMillis() / 1000L) - totalDurSec
            val rows = resolved.map { (tid, durMs) ->
                val r = Triple(cursorSec, durMs, tid)
                cursorSec += (durMs / 1000L).coerceAtLeast(30L)
                r
            }
            appendManualChunkRows(rows)
            rows.size
        }
    }

    /**
     * Removes the most recent manual play for any version of `songId` (undo if accidentally tapped).
     */
    suspend fun removeLastManualTrackPlay(songId: String): Boolean = withContext(Dispatchers.IO) {
        userWriteMutex.withLock {
            val model = _state.value.model
            val canonSid = model.songOf[songId] ?: songId
            val targetTids = (model.songs[canonSid]?.versions.orEmpty() + listOf(songId, canonSid)).toSet()

            var bestChunkId: String? = null
            var bestIdx = -1
            var bestTs = Long.MIN_VALUE

            for ((cid, chunk) in chunksMap) {
                if (chunk.src != "man" && !cid.startsWith("man:")) continue
                val arr = runCatching { json.parseToJsonElement(chunk.dataJson).jsonArray }.getOrNull() ?: continue
                arr.forEachIndexed { idx, el ->
                    val row = el as? JsonArray ?: return@forEachIndexed
                    val ts = row.getOrNull(0)?.jsonPrimitive?.longOrNull ?: return@forEachIndexed
                    val tid = row.getOrNull(2)?.jsonPrimitive?.contentOrNull ?: return@forEachIndexed
                    if (tid in targetTids && ts >= bestTs) {
                        bestTs = ts
                        bestChunkId = cid
                        bestIdx = idx
                    }
                }
            }

            val cid = bestChunkId ?: return@withLock false
            val chunk = chunksMap[cid] ?: return@withLock false
            val arr = runCatching { json.parseToJsonElement(chunk.dataJson).jsonArray }.getOrNull() ?: return@withLock false
            val kept = mutableListOf<Triple<Long, Long, String>>()
            arr.forEachIndexed { idx, el ->
                if (idx == bestIdx) return@forEachIndexed
                val row = el as? JsonArray ?: return@forEachIndexed
                val ts = row.getOrNull(0)?.jsonPrimitive?.longOrNull ?: return@forEachIndexed
                val ms = row.getOrNull(1)?.jsonPrimitive?.longOrNull ?: 0L
                val tid = row.getOrNull(2)?.jsonPrimitive?.contentOrNull ?: return@forEachIndexed
                kept.add(Triple(ts, ms, tid))
            }
            val dataStr = buildJsonArray {
                for ((ts, ms, tid) in kept) {
                    add(buildJsonArray { add(JsonPrimitive(ts)); add(JsonPrimitive(ms)); add(JsonPrimitive(tid)) })
                }
            }.toString()
            val nowMs = System.currentTimeMillis()
            val ce = ChunkEntity(cid, "man", dataStr, kept.size, nowMs)
            chunksMap[cid] = ce.toRecord()
            dao.upsertChunks(listOf(ce))
            rebuildModel()
            writeAndSync("chunks", cid, mapOf("id" to cid, "src" to "man", "data" to dataStr, "n" to kept.size))
            true
        }
    }

    fun manualPlayCountForSong(songId: String): Int {
        val model = _state.value.model
        val canonSid = model.songOf[songId] ?: songId
        return model.manualPlayCounts[canonSid] ?: 0
    }

    // ==================== LAST.FM SCROBBLE SYNC ====================

    private suspend fun syncLastFm(cfg: LastFmConfig, maxPages: Int = 10) {
        val stateRec = kvMap["lfm.state"]?.vJson?.let {
            runCatching { json.decodeFromString<LastFmState>(it) }.getOrNull()
        } ?: LastFmState(0L)
        val toSec = System.currentTimeMillis() / 1000L
        val firstPage = musicApi.getLastFmRecentPage(cfg, stateRec.last, toSec, 1)

        if (firstPage.nowPlaying != null || kvMap["lfm.now"]?.vJson != "null") {
            putKv("lfm.now", if (firstPage.nowPlaying != null) json.encodeToString(firstPage.nowPlaying) else "null")
        }

        var lastTs = stateRec.last
        var addedTotal = 0
        var pagesFetched = 0
        val newNames = mutableListOf<NameEntity>()
        val monthBuckets = LinkedHashMap<String, MutableList<Pair<Long, String>>>()

        val startPage = firstPage.totalPages.coerceAtLeast(1)
        for (p in startPage downTo 1) {
            if (pagesFetched >= maxPages) break
            val pageData = if (p == 1) firstPage else musicApi.getLastFmRecentPage(cfg, stateRec.last, toSec, p)
            pagesFetched++
            for (sc in pageData.tracks) {
                val nk = TextNormalizer.nameKey(sc.artist, sc.track, sc.album)
                val nid = TextNormalizer.nameIdHash(nk)
                if (!namesMap.containsKey(nid)) {
                    val ne = NameEntity(nid, nk, sc.artist, sc.track, sc.album, null, "new", 0, 0L, System.currentTimeMillis())
                    namesMap[nid] = ne.toRecord()
                    newNames.add(ne)
                }
                val ym = Instant.ofEpochSecond(sc.uts).atZone(ZoneId.of("UTC")).format(DateTimeFormatter.ofPattern("yyyy-MM"))
                monthBuckets.getOrPut(ym) { mutableListOf() }.add(sc.uts to nid)
                if (sc.uts > lastTs) lastTs = sc.uts
            }
        }

        if (newNames.isNotEmpty()) {
            dao.upsertNames(newNames)
            batchWriteAndSync("names", newNames.map { ne ->
                ne.id to mapOf(
                    "id" to ne.id, "k" to ne.k, "artist" to ne.artist, "track" to ne.track,
                    "album" to ne.album, "tid" to null, "st" to "new", "tries" to 0, "nt" to 0L
                )
            })
        }

        for ((ym, entries) in monthBuckets) {
            val chunkId = "lfm:$ym"
            val existingArr = chunksMap[chunkId]?.dataJson?.let {
                runCatching { json.parseToJsonElement(it).jsonArray }.getOrNull()
            } ?: JsonArray(emptyList())
            val seen = HashSet<String>()
            val merged = mutableListOf<Pair<Long, String>>()
            for (el in existingArr) {
                val pair = el as? JsonArray ?: continue
                val ts = pair.getOrNull(0)?.jsonPrimitive?.longOrNull ?: continue
                val nid = pair.getOrNull(1)?.jsonPrimitive?.contentOrNull ?: continue
                if (seen.add("$ts:$nid")) merged.add(ts to nid)
            }
            var addedChunk = 0
            for (e in entries) {
                if (seen.add("${e.first}:${e.second}")) {
                    merged.add(e)
                    addedChunk++
                }
            }
            if (addedChunk > 0) {
                merged.sortBy { it.first }
                val dataStr = buildJsonArray {
                    for ((ts, nid) in merged) {
                        add(buildJsonArray { add(JsonPrimitive(ts)); add(JsonPrimitive(nid)) })
                    }
                }.toString()
                val ce = ChunkEntity(chunkId, "lfm", dataStr, merged.size, System.currentTimeMillis())
                chunksMap[chunkId] = ce.toRecord()
                dao.upsertChunks(listOf(ce))
                writeAndSync("chunks", chunkId, mapOf("id" to chunkId, "src" to "lfm", "data" to dataStr, "n" to merged.size))
                addedTotal += addedChunk
            }
        }

        if (lastTs > stateRec.last) {
            putKv("lfm.state", json.encodeToString(LastFmState(lastTs)))
        }
        putKv(
            "lfm.status",
            json.encodeToString(LastFmSyncStatus(ok = true, at = System.currentTimeMillis(), added = addedTotal, done = pagesFetched >= startPage))
        )
        if (addedTotal > 0 || newNames.isNotEmpty()) {
            rebuildModel()
        }
    }

    // ==================== LISTENBRAINZ SCROBBLE SYNC (100% Free — ideal with Melo!) ====================

    private suspend fun syncListenBrainz(cfg: app.solco.music.data.model.ListenBrainzConfig, maxPages: Int = 10) {
        val nowPlaying = runCatching { musicApi.getListenBrainzPlayingNow(cfg) }.getOrNull()
        if (nowPlaying != null || kvMap["lb.now"]?.vJson != "null") {
            putKv("lb.now", if (nowPlaying != null) json.encodeToString(nowPlaying) else "null")
        }

        val stateRec = kvMap["lb.state"]?.vJson?.let {
            runCatching { json.decodeFromString<app.solco.music.data.model.ListenBrainzState>(it) }.getOrNull()
        } ?: app.solco.music.data.model.ListenBrainzState(0L)

        val minTs = if (stateRec.last > 10L) stateRec.last - 10L else 0L
        val listens = musicApi.getListenBrainzListens(cfg, minTs = minTs, maxPages = maxPages)

        var lastTs = stateRec.last
        var addedTotal = 0
        val newNames = mutableListOf<NameEntity>()
        val monthBuckets = LinkedHashMap<String, MutableList<Pair<Long, String>>>()

        for (sc in listens) {
            val nk = TextNormalizer.nameKey(sc.artist, sc.track, sc.album)
            val nid = TextNormalizer.nameIdHash(nk)
            if (!namesMap.containsKey(nid)) {
                val ne = NameEntity(nid, nk, sc.artist, sc.track, sc.album, null, "new", 0, 0L, System.currentTimeMillis())
                namesMap[nid] = ne.toRecord()
                newNames.add(ne)
            }
            val ym = Instant.ofEpochSecond(sc.uts).atZone(ZoneId.of("UTC")).format(DateTimeFormatter.ofPattern("yyyy-MM"))
            monthBuckets.getOrPut(ym) { mutableListOf() }.add(sc.uts to nid)
            if (sc.uts > lastTs) lastTs = sc.uts
        }

        if (newNames.isNotEmpty()) {
            dao.upsertNames(newNames)
            batchWriteAndSync("names", newNames.map { ne ->
                ne.id to mapOf(
                    "id" to ne.id, "k" to ne.k, "artist" to ne.artist, "track" to ne.track,
                    "album" to ne.album, "tid" to null, "st" to "new", "tries" to 0, "nt" to 0L
                )
            })
        }

        for ((ym, entries) in monthBuckets) {
            val chunkId = "lb:$ym"
            val existingArr = chunksMap[chunkId]?.dataJson?.let {
                runCatching { json.parseToJsonElement(it).jsonArray }.getOrNull()
            } ?: JsonArray(emptyList())
            val seen = HashSet<String>()
            val merged = mutableListOf<Pair<Long, String>>()
            for (el in existingArr) {
                val pair = el as? JsonArray ?: continue
                val ts = pair.getOrNull(0)?.jsonPrimitive?.longOrNull ?: continue
                val nid = pair.getOrNull(1)?.jsonPrimitive?.contentOrNull ?: continue
                if (seen.add("$ts:$nid")) merged.add(ts to nid)
            }
            var addedChunk = 0
            for (e in entries) {
                if (seen.add("${e.first}:${e.second}")) {
                    merged.add(e)
                    addedChunk++
                }
            }
            if (addedChunk > 0) {
                merged.sortBy { it.first }
                val dataStr = buildJsonArray {
                    for ((ts, nid) in merged) {
                        add(buildJsonArray { add(JsonPrimitive(ts)); add(JsonPrimitive(nid)) })
                    }
                }.toString()
                val ce = ChunkEntity(chunkId, "lb", dataStr, merged.size, System.currentTimeMillis())
                chunksMap[chunkId] = ce.toRecord()
                dao.upsertChunks(listOf(ce))
                writeAndSync("chunks", chunkId, mapOf("id" to chunkId, "src" to "lb", "data" to dataStr, "n" to merged.size))
                addedTotal += addedChunk
            }
        }

        // Only advance lb.state cursor if we didn't hit the page cap with an unfetched history gap!
        val oldestFetchedTs = listens.firstOrNull()?.uts ?: 0L
        val hitPageCapWithGap = stateRec.last > 0L && listens.size >= maxPages * 100 && oldestFetchedTs > minTs
        if (lastTs > stateRec.last && !hitPageCapWithGap) {
            putKv("lb.state", json.encodeToString(app.solco.music.data.model.ListenBrainzState(lastTs)))
        }
        putKv(
            "lb.status",
            json.encodeToString(
                app.solco.music.data.model.ListenBrainzSyncStatus(
                    ok = true, at = System.currentTimeMillis(), added = addedTotal
                )
            )
        )
        if (addedTotal > 0 || newNames.isNotEmpty()) {
            rebuildModel()
        } else {
            // Always push live Now Playing ("lb.now") and status updates immediately to UI
            _state.update { it.copy(kv = kvMap.toMap()) }
        }
    }

    // ==================== MULTI-SOURCE SMART TRACK MATCHER ====================

    /**
     * Fast, dedicated resolver for brand-new unresolved listens (ListenBrainz / Melo / Spotishit / Last.fm).
     * Runs on its own mutex so new listens are NEVER blocked by background stub/album hydration!
     * Uses exponential backoff (`tries`/`nt`) on misses unless [force] is true (manual "Auto-collega").
     */
    suspend fun resolveUnresolvedTracksOnly(maxItems: Int = 80, force: Boolean = false) = withContext(Dispatchers.IO) {
        if (!unresolvedMatcherMutex.tryLock()) return@withContext
        try {
            val nowMs = System.currentTimeMillis()
            val unresolvedList = _state.value.model.unresolved.values
                .filter { entry ->
                    if (force) return@filter true
                    val nr = namesMap[entry.nameId]
                    nr == null || nr.nt <= nowMs
                }
                .sortedByDescending { it.count }
                .take(maxItems)
            if (unresolvedList.isEmpty()) return@withContext

            enterMatcher("Brani 0/${unresolvedList.size}")
            val spCfg = _state.value.spotifyConfig
            val hasSpotify = spCfg.id.isNotBlank() && spCfg.secret.isNotBlank()

            // Build local fast lookup index of already-known tracks!
            val localIndex = HashMap<String, String>()
            for (t in _state.value.model.tracks.values) {
                if (t.st != "ok" && t.st != "part") continue
                val aNorm = TextNormalizer.norm(t.artists.firstOrNull()?.second)
                val tClean = TextNormalizer.cleanTrackTitle(t.name)
                if (aNorm.isNotEmpty() && tClean.isNotEmpty()) {
                    localIndex.putIfAbsent("$aNorm|$tClean", t.id)
                }
            }

            var matchedCount = 0
            try {
                unresolvedList.forEachIndexed { idx, entry ->
                    _state.update { it.copy(matchProgress = "Brani ${idx + 1}/${unresolvedList.size}") }
                    val primaryArtist = TextNormalizer.splitArtistString(entry.artist).firstOrNull() ?: entry.artist.trim()
                    val aNorm = TextNormalizer.norm(primaryArtist)
                    val tClean = TextNormalizer.cleanTrackTitle(entry.track)

                    // 1. Instant local catalog match (zero network calls!)
                    val localHit = localIndex["$aNorm|$tClean"]
                    if (localHit != null) {
                        markNameMatched(entry.nameId, localHit)
                        matchedCount++
                        return@forEachIndexed
                    }

                    // 2. Spotify search (exact + cleaned title fallback)
                    var best: MatchedTrackResult? = null
                    if (hasSpotify) {
                        val spCands = try {
                            musicApi.searchSpotifyTracks(spCfg, entry.artist, entry.track, entry.album)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            emptyList()
                        }
                        best = spCands.firstOrNull { musicApi.isStrongMatch(it, aNorm, tClean) }
                    }

                    // 3. Deezer fallback (finds tracks Spotify misses or when Spotify creds are missing!)
                    if (best == null) {
                        val dzCands = try {
                            musicApi.searchDeezerTracks(entry.artist, entry.track, entry.album)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            emptyList()
                        }
                        best = dzCands.firstOrNull { musicApi.isStrongMatch(it, aNorm, tClean) }
                    }

                    if (best != null) {
                        persistMatchedTrackAndAlbum(best)
                        markNameMatched(entry.nameId, best.trackId)
                        localIndex["$aNorm|$tClean"] = best.trackId
                        matchedCount++
                    } else {
                        // Exponential backoff (15m, 30m, 1h, 2h, ..., capped at 24h) so unmatchable tracks don't storm the API every 15s
                        val nr = namesMap[entry.nameId]
                        if (nr != null) {
                            val nextTries = (nr.tries + 1).coerceAtMost(20)
                            val shift = (nextTries - 1).coerceIn(0, 7)
                            val backoffMs = (15L * 60_000L * (1L shl shift)).coerceAtMost(24L * 3600_000L)
                            val retryAt = System.currentTimeMillis() + backoffMs
                            val updated = nr.copy(tries = nextTries, nt = retryAt)
                            namesMap[entry.nameId] = updated
                            dao.upsertNames(
                                listOf(
                                    NameEntity(
                                        updated.id, updated.k, updated.artist, updated.track, updated.album,
                                        updated.tid, updated.st, updated.tries, updated.nt, updated.u
                                    )
                                )
                            )
                        }
                    }
                }
                if (matchedCount > 0) rebuildModel()
            } finally {
                exitMatcher()
            }
        } finally {
            unresolvedMatcherMutex.unlock()
        }
    }

    suspend fun runSmartMatcher(maxItems: Int = 80, force: Boolean = false) = withContext(Dispatchers.IO) {
        resolveUnresolvedTracksOnly(maxItems, force = force)
        // ALWAYS run stub & album resolution even when unresolvedList is empty!
        resolveStubTracksAndArtists(force = force)
    }

    /**
     * Resolves stub / missing-album / "?" tracks & albums in newest-first priority order so
     * newly imported Spotify Extended History plays appear immediately in Album rankings (7d/30d/all)
     * with real cover art and full tracklists — even when Spotify Web API returns 403 or has no keys!
     */
    suspend fun resolveStubTracksAndArtists(force: Boolean = false) = withContext(Dispatchers.IO) {
        if (!stubResolverMutex.tryLock()) return@withContext
        try {
            resolveStubTracksAndArtistsLocked(force = force)
        } finally {
            stubResolverMutex.unlock()
        }
    }

    private suspend fun resolveStubTracksAndArtistsLocked(force: Boolean = false) {
        val model = _state.value.model
        val lastPlayedByTid = HashMap<String, Long>()
        for (p in model.plays) {
            val prev = lastPlayedByTid[p.trackId] ?: 0L
            if (p.ts > prev) lastPlayedByTid[p.trackId] = p.ts
        }

        val albumsToHydrate = LinkedHashSet<String>()

        // Prioritize most recently played genuine stubs first (so last 7 days' plays ALWAYS resolve FIRST!)
        // Valid st=="ok" tracks whose album is merely not yet fetched go straight to albumsToHydrate!
        val stubCandidates = model.tracks.values
            .filter {
                if (it.id.startsWith("loc_tr:")) return@filter false
                val rawRec = tracksMap[it.id]
                val rawAlbumId = rawRec?.album?.takeIf { a -> a.isNotBlank() }
                if (it.st == "ok" && rawAlbumId != null && !rawAlbumId.startsWith("hint:") && albumsMap[rawAlbumId]?.st != "ok") {
                    albumsToHydrate.add(rawAlbumId)
                }
                if (!force && (rawRec?.tries ?: 0) >= 3) return@filter false
                val missingRealAlbum = rawAlbumId == null || rawAlbumId.startsWith("hint:")
                it.st == "stub" || missingRealAlbum ||
                    it.name == "?" || it.name == "…" || it.name == "Brano sconosciuto" ||
                    it.artists.isEmpty() || it.artists.any { a -> a.second == "?" || a.second == "…" }
            }
            .sortedByDescending { lastPlayedByTid[it.id] ?: 0L }

        val cutoff30d = System.currentTimeMillis() / 1000L - 30L * 86400L
        for (p in model.plays.asReversed()) {
            if (p.ts < cutoff30d) break
            val alId = tracksMap[p.trackId]?.album?.takeIf { it.isNotBlank() && !it.startsWith("hint:") } ?: continue
            if (albumsMap[alId]?.st != "ok") albumsToHydrate.add(alId)
        }

        // Also find recently played Deezer tracks with only 1 stored artist so we can enrich them with full contributors[] feats!
        val singleArtistDzCandidates = model.tracks.values
            .filter { t ->
                t.id.startsWith("dz:") &&
                    t.id !in enrichedDzIds &&
                    (lastPlayedByTid[t.id] ?: 0L) > 0L &&
                    ModelEngine.parseArtistsList(tracksMap[t.id]?.artistsJson.orEmpty()).size <= 1
            }
            .sortedByDescending { lastPlayedByTid[it.id] ?: 0L }
            .take(40)

        if (stubCandidates.isEmpty() && albumsToHydrate.isEmpty() && singleArtistDzCandidates.isEmpty()) return

        enterMatcher("Collego album…")
        val spCfg = _state.value.spotifyConfig
        val hasSpotify = spCfg.id.isNotBlank() && spCfg.secret.isNotBlank()
        var resolvedAny = false
        val resolvedIds = HashSet<String>()

        try {
            // 1. Instant local catalog match (0 network calls — copies album/dur/isrc from any resolved version)
            val localResolvedByKey = HashMap<String, TrackRecord>()
            for (t in model.tracks.values) {
                if (t.st != "ok" || t.albumId.isNullOrBlank() || t.albumId.startsWith("hint:")) continue
                val aNorm = TextNormalizer.norm(t.artists.firstOrNull()?.second)
                val tClean = TextNormalizer.cleanTrackTitle(t.name)
                if (aNorm.isNotEmpty() && tClean.isNotEmpty()) {
                    val rawRec = tracksMap[t.id] ?: continue
                    localResolvedByKey.putIfAbsent("$aNorm|$tClean", rawRec)
                }
            }
            val nowMs = System.currentTimeMillis()
            for (stub in stubCandidates) {
                if (stub.name == "?" || stub.name == "…" || stub.name == "Brano sconosciuto") continue
                val aNorm = TextNormalizer.norm(stub.artists.firstOrNull()?.second)
                val tClean = TextNormalizer.cleanTrackTitle(stub.name)
                if (aNorm.isEmpty() || tClean.isEmpty()) continue
                val hit = localResolvedByKey["$aNorm|$tClean"] ?: continue
                if (hit.id == stub.id || hit.album.isNullOrBlank()) continue
                val te = TrackEntity(
                    id = stub.id, name = hit.name, album = hit.album, dur = hit.dur, isrc = hit.isrc,
                    artistsJson = hit.artistsJson, hintJson = null, st = "ok",
                    disc = hit.disc, num = hit.num, tries = 0, u = nowMs
                )
                tracksMap[stub.id] = te.toRecord()
                dao.upsertTracks(listOf(te))
                writeAndSync(
                    "tracks", stub.id,
                    mapOf(
                        "id" to stub.id, "name" to te.name, "album" to te.album, "dur" to te.dur,
                        "isrc" to te.isrc, "artists" to te.artistsJson, "hint" to null, "st" to "ok",
                        "disc" to te.disc, "num" to te.num, "tries" to 0
                    )
                )
                hit.album?.let { albumsToHydrate.add(it) }
                resolvedIds.add(stub.id)
                resolvedAny = true
            }
            if (resolvedAny) rebuildModel()

            // 2. ULTRA-FAST ALBUM-FIRST DEEZER RESOLUTION for Spotify stubs with (artist, albumHint)!
            // Groups all tracks of the same album together -> 2 HTTP calls resolve ALL tracks + full album + cover art!
            data class AlbumHintGroup(
                val artistName: String,
                val albumHint: String,
                val stubs: MutableList<app.solco.music.data.model.ResolvedTrack> = mutableListOf(),
                var latestPlayTs: Long = 0L
            )
            val albumGroups = LinkedHashMap<String, AlbumHintGroup>()
            for (stub in stubCandidates) {
                if (stub.id in resolvedIds) continue
                val alHint = stub.albumHint?.trim().orEmpty()
                val artName = stub.artists.firstOrNull()?.second?.takeIf { it.isNotBlank() && it != "?" && it != "…" }
                    ?: continue
                if (alHint.isBlank()) continue
                val gKey = "${TextNormalizer.norm(artName)}|${TextNormalizer.cleanAlbumTitle(alHint)}"
                val grp = albumGroups.getOrPut(gKey) { AlbumHintGroup(artName, alHint) }
                grp.stubs.add(stub)
                val ts = lastPlayedByTid[stub.id] ?: 0L
                if (ts > grp.latestPlayTs) grp.latestPlayTs = ts
            }

            val topGroups = albumGroups.values
                .sortedByDescending { it.latestPlayTs }
                .take(45)

            topGroups.forEachIndexed { idx, grp ->
                _state.update { it.copy(matchProgress = "Album ${idx + 1}/${topGroups.size}") }
                val dzAlId = try {
                    musicApi.searchDeezerAlbumId(grp.artistName, grp.albumHint)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                } ?: return@forEachIndexed
                val full = try {
                    musicApi.getDeezerAlbum(dzAlId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                } ?: return@forEachIndexed
                persistFullAlbum(full)
                val fullByCleanTitle = HashMap<String, MatchedTrackResult>()
                for (ft in full.tracks) {
                    val ct = TextNormalizer.cleanTrackTitle(ft.title)
                    if (ct.isNotEmpty()) fullByCleanTitle.putIfAbsent(ct, ft)
                }
                for (stub in grp.stubs) {
                    val stClean = TextNormalizer.cleanTrackTitle(stub.name)
                    val matchedTrack = fullByCleanTitle[stClean]
                        ?: full.tracks.firstOrNull { ft ->
                            val ct = TextNormalizer.cleanTrackTitle(ft.title)
                            ct.length >= 4 && stClean.length >= 4 && (ct.startsWith(stClean) || stClean.startsWith(ct))
                        }
                    // Preserve any extra featuring artists already known on the stub!
                    val baseArtists = matchedTrack?.trackArtists ?: full.artists
                    val mergedArtists = (baseArtists + stub.artists).distinctBy { TextNormalizer.norm(it.second) }
                    val mapped = if (matchedTrack != null) {
                        matchedTrack.copy(trackId = stub.id, trackArtists = mergedArtists)
                    } else {
                        MatchedTrackResult(
                            trackId = stub.id,
                            title = stub.name,
                            albumId = full.id,
                            albumName = full.name,
                            albumType = full.type,
                            albumTotal = full.total,
                            albumDate = full.date,
                            albumImg = full.img,
                            albumArtists = full.artists,
                            trackArtists = mergedArtists.ifEmpty { stub.artists },
                            durMs = stub.dur,
                            isrc = stub.isrc,
                            disc = stub.disc,
                            trackNum = stub.num,
                            source = "dz"
                        )
                    }
                    persistMatchedTrackLightweight(mapped)
                    resolvedIds.add(stub.id)
                    resolvedAny = true
                }
                if ((idx + 1) % 3 == 0 || idx == topGroups.lastIndex) rebuildModel()
            }

            // 3. Spotify batch tracks API (if configured — gracefully skipped if Dev Mode returns 403/empty)
            val remainingStubs = stubCandidates.filter { it.id !in resolvedIds }
            val spIds = remainingStubs.filter { TextNormalizer.isSpotifyId(it.id) }.map { it.id }.take(150)
            if (hasSpotify && spIds.isNotEmpty()) {
                val fetched = try {
                    musicApi.getSpotifyTracksBatch(spCfg, spIds)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
                for (m in fetched) {
                    persistMatchedTrackLightweight(m)
                    m.albumId?.let { albumsToHydrate.add(it) }
                    resolvedIds.add(m.trackId)
                    resolvedAny = true
                }
                if (fetched.isNotEmpty()) rebuildModel()
            }

            // 4. Track-level Deezer fallback for remaining recent stubs (singles / no albumHint / unmatched albums)
            val stillRemaining = remainingStubs.filter { it.id !in resolvedIds }.take(120)
            stillRemaining.forEachIndexed { idx, stub ->
                _state.update { it.copy(matchProgress = "Brani ${idx + 1}/${stillRemaining.size}") }
                var matchedHere = false
                if (stub.id.startsWith("dz:")) {
                    val m = try {
                        musicApi.getDeezerTrack(stub.id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    if (m != null) {
                        persistMatchedTrackLightweight(m)
                        m.albumId?.let { albumsToHydrate.add(it) }
                        resolvedIds.add(stub.id)
                        resolvedAny = true
                        matchedHere = true
                    }
                } else {
                    val artistName = stub.artists.firstOrNull()?.second?.takeIf { it.isNotBlank() && it != "?" && it != "…" }
                    val trackName = stub.name.takeIf { it.isNotBlank() && it != "?" && it != "…" && it != "Brano sconosciuto" }
                    if (artistName != null && trackName != null) {
                        val albumHint = stub.albumHint.orEmpty()
                        val aNorm = TextNormalizer.norm(artistName)
                        val tClean = TextNormalizer.cleanTrackTitle(trackName)
                        val dzCands = try {
                            musicApi.searchDeezerTracks(artistName, trackName, albumHint)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            emptyList()
                        }
                        val best = dzCands.firstOrNull { musicApi.isStrongMatch(it, aNorm, tClean) }
                        if (best != null) {
                            // Fetch full Deezer track details so contributors[] featuring artists are included!
                            val enriched = if (best.trackId.startsWith("dz:") && best.trackArtists.size <= 1) {
                                try {
                                    musicApi.getDeezerTrack(best.trackId) ?: best
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    best
                                }
                            } else best
                            val mapped = enriched.copy(trackId = stub.id)
                            persistMatchedTrackLightweight(mapped)
                            mapped.albumId?.let { albumsToHydrate.add(it) }
                            resolvedIds.add(stub.id)
                            resolvedAny = true
                            matchedHere = true
                        }
                    }
                }
                if (!matchedHere) {
                    val rawRec = tracksMap[stub.id]
                    if (rawRec != null) {
                        val updated = rawRec.copy(tries = (rawRec.tries + 1).coerceAtMost(10))
                        tracksMap[stub.id] = updated
                        dao.upsertTracks(
                            listOf(
                                TrackEntity(
                                    updated.id, updated.name, updated.album, updated.dur, updated.isrc,
                                    updated.artistsJson, updated.hintJson, updated.st, updated.disc, updated.num, updated.tries, updated.u
                                )
                            )
                        )
                    }
                }
                if ((idx + 1) % 10 == 0) rebuildModel()
            }

            // 5. Hydrate all partial / missing albums touched by recent plays so they get full tracklists & covers!
            var hydratedAny = false
            val hydrateList = albumsToHydrate.filter { !it.startsWith("hint:") && albumsMap[it]?.st != "ok" }.take(50)
            hydrateList.forEachIndexed { idx, alId ->
                _state.update { it.copy(matchProgress = "Copertine ${idx + 1}/${hydrateList.size}") }
                val loaded = try {
                    ensureAlbumLoaded(alId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                if (loaded) hydratedAny = true
            }

            // 6. Enrich existing single-artist Deezer tracks with full contributors[] featuring artists!
            var enrichedFeatsAny = false
            singleArtistDzCandidates.forEachIndexed { idx, t ->
                enrichedDzIds.add(t.id)
                _state.update { it.copy(matchProgress = "Feat ${idx + 1}/${singleArtistDzCandidates.size}") }
                val fullDz = try {
                    musicApi.getDeezerTrack(t.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                } ?: return@forEachIndexed
                if (fullDz.trackArtists.size > 1) {
                    persistMatchedTrackLightweight(fullDz)
                    enrichedFeatsAny = true
                }
            }

            if (resolvedAny || hydratedAny || enrichedFeatsAny) rebuildModel()
        } finally {
            exitMatcher()
        }
    }

    private suspend fun persistMatchedTrackLightweight(m: MatchedTrackResult) {
        val now = System.currentTimeMillis()
        val existingRec = tracksMap[m.trackId]
        val existingArtists = existingRec?.artistsJson
        val existingCount = existingArtists?.let { ModelEngine.parseArtistsList(it).size } ?: 0
        val artistsJson = if (existingCount > m.trackArtists.size && !existingArtists.isNullOrBlank()) {
            existingArtists
        } else {
            encodePairs(m.trackArtists)
        }
        val finalDur = if (m.durMs > 0L) m.durMs else (existingRec?.dur ?: 0L)
        val finalIsrc = m.isrc?.takeIf { it.isNotBlank() } ?: existingRec?.isrc
        val te = TrackEntity(
            id = m.trackId, name = m.title, album = m.albumId, dur = finalDur, isrc = finalIsrc,
            artistsJson = artistsJson, hintJson = null, st = "ok", disc = m.disc, num = m.trackNum, tries = 0, u = now
        )
        tracksMap[m.trackId] = te.toRecord()
        dao.upsertTracks(listOf(te))
        writeAndSync(
            "tracks", m.trackId,
            mapOf(
                "id" to m.trackId, "name" to m.title, "album" to m.albumId, "dur" to finalDur,
                "isrc" to finalIsrc, "artists" to artistsJson, "hint" to null, "st" to "ok",
                "disc" to m.disc, "num" to m.trackNum, "tries" to 0
            )
        )
        for ((aid, aname) in (m.trackArtists + m.albumArtists).distinctBy { it.first }) {
            val cur = artistsMap[aid]
            if (cur == null || cur.name == "…" || cur.name == "?") {
                val ae = ArtistEntity(aid, aname, cur?.img, cur?.st ?: "stub", 0, now)
                artistsMap[aid] = ae.toRecord()
                dao.upsertArtists(listOf(ae))
                writeAndSync("artists", aid, mapOf("id" to aid, "name" to aname, "img" to cur?.img, "st" to ae.st, "tries" to 0))
            }
        }
        val alId = m.albumId
        if (!alId.isNullOrBlank()) {
            val curAl = albumsMap[alId]
            if (curAl == null) {
                val alArtJson = encodePairs(m.albumArtists)
                val alTracksJson = buildJsonArray { add(JsonPrimitive(m.trackId)) }.toString()
                val ae = AlbumEntity(alId, m.albumName ?: m.title, m.albumType, m.albumTotal, m.albumDate, m.albumImg, alArtJson, alTracksJson, "part", 0, now)
                albumsMap[alId] = ae.toRecord()
                dao.upsertAlbums(listOf(ae))
                writeAndSync(
                    "albums", alId,
                    mapOf(
                        "id" to alId, "name" to ae.name, "type" to ae.type, "total" to ae.total,
                        "date" to ae.date, "img" to ae.img, "artists" to alArtJson, "tracks" to alTracksJson,
                        "st" to "part", "tries" to 0
                    )
                )
            } else if (curAl.st != "ok") {
                val existingIds = runCatching {
                    json.parseToJsonElement(curAl.tracksJson).jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull }
                }.getOrDefault(emptyList())
                if (m.trackId !in existingIds) {
                    val updatedIds = existingIds + m.trackId
                    val alTracksJson = buildJsonArray { updatedIds.forEach { add(JsonPrimitive(it)) } }.toString()
                    val bestTotal = maxOf(curAl.total ?: 0, m.albumTotal ?: 0, updatedIds.size)
                    val ae = AlbumEntity(
                        id = curAl.id,
                        name = curAl.name.ifBlank { m.albumName ?: m.title },
                        type = curAl.type.ifBlank { m.albumType },
                        total = bestTotal,
                        date = curAl.date.ifBlank { m.albumDate },
                        img = curAl.img ?: m.albumImg,
                        artistsJson = curAl.artistsJson,
                        tracksJson = alTracksJson,
                        st = curAl.st,
                        tries = curAl.tries,
                        u = now
                    )
                    albumsMap[alId] = ae.toRecord()
                    dao.upsertAlbums(listOf(ae))
                    writeAndSync(
                        "albums", alId,
                        mapOf(
                            "id" to alId, "name" to ae.name, "type" to ae.type, "total" to ae.total,
                            "date" to ae.date, "img" to ae.img, "artists" to ae.artistsJson, "tracks" to alTracksJson,
                            "st" to ae.st, "tries" to ae.tries
                        )
                    )
                }
            }
        }
    }

    /**
     * Refreshes artist profile photos across the library using:
     * 1. Spotify public oEmbed (always returns Spotify's latest live profile photo, zero 403s/keys needed!)
     * 2. Deezer search ranked by nb_fan descending (rejecting empty /artist// placeholders)
     * Updates canonical ID AND all merged aliases, then clears Coil's memory cache so changes appear immediately.
     */
    suspend fun refreshArtistImages(force: Boolean = false): Pair<Int, Int> = withContext(Dispatchers.IO) {
        if (!photoRefreshMutex.tryLock()) return@withContext (0 to 0)
        try {
            val lastRefresh = dao.getMeta("artists_photo_refresh_ms")?.toLongOrNull() ?: 0L
            val sevenDaysMs = 7L * 24L * 3600L * 1000L
            if (!force && System.currentTimeMillis() - lastRefresh < sevenDaysMs) return@withContext (0 to 0)

            val model = _state.value.model
            val stats = _state.value.statsAll
            val orderedArtists = stats.artist.entries
                .sortedByDescending { it.value.plays }
                .mapNotNull { model.artists[it.key] }
                .filter { it.name.isNotBlank() && it.name != "?" && it.name != "…" }

            if (orderedArtists.isEmpty()) return@withContext (0 to 0)

            val total = orderedArtists.size
            _state.update { it.copy(refreshingPhotos = true, photoProgress = "0/$total") }
            val now = System.currentTimeMillis()
            var updatedCount = 0
            var checkedCount = 0

            try {
                val batchToSave = mutableListOf<ArtistEntity>()

                suspend fun flushBatch() {
                    if (batchToSave.isEmpty()) return
                    val snapshot = batchToSave.toList()
                    batchToSave.clear()
                    dao.upsertArtists(snapshot)
                    batchWriteAndSync("artists", snapshot.map { ae ->
                        ae.id to mapOf("id" to ae.id, "name" to ae.name, "img" to ae.img, "st" to "ok", "tries" to 0)
                    })
                    context.imageLoader.memoryCache?.clear()
                    rebuildModel()
                }

                // Process in fast parallel waves of 6 artists at a time
                for (wave in orderedArtists.chunked(6)) {
                    val results = coroutineScope {
                        wave.map { art ->
                            async {
                                val spId = when {
                                    TextNormalizer.isSpotifyId(art.id) -> art.id
                                    else -> art.aliases.firstOrNull { TextNormalizer.isSpotifyId(it) }
                                }
                                var freshImg: String? = null
                                var freshName: String? = null

                                // 1. Spotify live oEmbed (works for ALL Spotify artists without API limits/403!)
                                if (spId != null) {
                                    val oembed = runCatching { musicApi.getSpotifyArtistOEmbedImage(spId) }.getOrNull()
                                    if (oembed != null && !oembed.second.isNullOrBlank()) {
                                        freshName = oembed.first.takeIf { it.isNotBlank() }
                                        freshImg = oembed.second
                                    }
                                }

                                // 2. Fallback to Deezer high-res picture_xl (ranked by nb_fan, empty URLs rejected)
                                if (freshImg == null) {
                                    val dz = runCatching { musicApi.findDeezerArtistProfile(art.name) }.getOrNull()
                                    if (dz != null && !dz.second.isNullOrBlank()) {
                                        freshImg = dz.second
                                    }
                                }

                                Triple(art, freshName, freshImg)
                            }
                        }.awaitAll()
                    }

                    for ((art, freshName, freshImg) in results) {
                        checkedCount++
                        if (!freshImg.isNullOrBlank() && (freshImg != art.img || force)) {
                            val finalName = freshName?.ifBlank { art.name } ?: art.name
                            val isChanged = freshImg != art.img
                            // Update canonical artist AND every alias so no stale alias image ever wins!
                            val allIds = (listOf(art.id) + art.aliases).distinct()
                            for (aid in allIds) {
                                val existing = artistsMap[aid]
                                if (existing == null || existing.img != freshImg) {
                                    val ae = ArtistEntity(aid, finalName, freshImg, "ok", 0, now)
                                    artistsMap[aid] = ae.toRecord()
                                    batchToSave.add(ae)
                                }
                            }
                            if (isChanged) updatedCount++
                        }
                    }

                    _state.update { it.copy(photoProgress = "$checkedCount/$total") }
                    if (batchToSave.size >= 18) {
                        flushBatch()
                    }
                }

                flushBatch()
                dao.putMeta(SyncMetaEntity("artists_photo_refresh_ms", now.toString()))
            } finally {
                _state.update { it.copy(refreshingPhotos = false, photoProgress = "") }
            }
            updatedCount to checkedCount
        } finally {
            photoRefreshMutex.unlock()
        }
    }

    private suspend fun markNameMatched(nameId: String, trackId: String) {
        val nr = namesMap[nameId] ?: return
        val now = System.currentTimeMillis()
        val updated = nr.copy(tid = trackId, st = "ok", tries = 0, nt = 0L, u = now)
        namesMap[nameId] = updated
        dao.upsertNames(listOf(NameEntity(updated.id, updated.k, updated.artist, updated.track, updated.album, updated.tid, "ok", 0, 0L, now)))
        writeAndSync(
            "names",
            updated.id,
            mapOf(
                "id" to updated.id, "k" to updated.k, "artist" to updated.artist,
                "track" to updated.track, "album" to updated.album, "tid" to trackId,
                "st" to "ok", "tries" to 0, "nt" to 0L
            )
        )
    }

    suspend fun ensureAlbumLoaded(albumId: String): Boolean = withContext(Dispatchers.IO) {
        val existing = albumsMap[albumId]
        if (existing != null && existing.st == "ok" && existing.tracksJson.length > 4) return@withContext true
        val spCfg = _state.value.spotifyConfig
        var full: FullAlbumResult? = when {
            TextNormalizer.isSpotifyId(albumId) && spCfg.id.isNotBlank() && spCfg.secret.isNotBlank() ->
                runCatching { musicApi.getSpotifyAlbum(spCfg, albumId) }.getOrNull()
            albumId.startsWith("dz:") -> runCatching { musicApi.getDeezerAlbum(albumId) }.getOrNull()
            else -> null
        }
        // Fallback to Deezer if Spotify album API returned null/403 or credentials are absent
        if (full == null) {
            val modelAl = _state.value.model.albums[albumId]
            val targetAlName = existing?.name?.takeIf { it.isNotBlank() && it != "…" }
                ?: modelAl?.name?.takeIf { it.isNotBlank() && it != "…" }
            if (targetAlName != null) {
                val resolvedArt = modelAl?.artists?.firstOrNull()?.second.orEmpty()
                val dzAlId = runCatching { musicApi.searchDeezerAlbumId(resolvedArt, targetAlName) }.getOrNull()
                if (dzAlId != null) {
                    full = runCatching { musicApi.getDeezerAlbum(dzAlId) }.getOrNull()
                }
            }
        }
        if (full != null) {
            persistFullAlbum(full)
            // If Deezer fallback resolved under a different ID than the requested stub albumId,
            // also hydrate the original albumId record so it doesn't stay stuck as an empty stub!
            if (full.id != albumId && existing != null) {
                val now = System.currentTimeMillis()
                val alArtJson = encodePairs(full.artists)
                val existingTracks = runCatching {
                    json.parseToJsonElement(existing.tracksJson).jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull }
                }.getOrDefault(emptyList())
                val mergedTrackIds = (existingTracks + full.tracks.map { it.trackId }).distinct()
                val alTracksJson = buildJsonArray { mergedTrackIds.forEach { add(JsonPrimitive(it)) } }.toString()
                val ae = AlbumEntity(
                    id = albumId,
                    name = existing.name.ifBlank { full.name },
                    type = full.type.ifBlank { existing.type },
                    total = maxOf(full.total, existing.total ?: 0, mergedTrackIds.size),
                    date = full.date.ifBlank { existing.date },
                    img = existing.img ?: full.img,
                    artistsJson = if (existing.artistsJson.length > 4) existing.artistsJson else alArtJson,
                    tracksJson = alTracksJson,
                    st = "ok",
                    tries = 0,
                    u = now
                )
                albumsMap[albumId] = ae.toRecord()
                dao.upsertAlbums(listOf(ae))
                writeAndSync(
                    "albums", albumId,
                    mapOf(
                        "id" to ae.id, "name" to ae.name, "type" to ae.type, "total" to ae.total,
                        "date" to ae.date, "img" to ae.img, "artists" to ae.artistsJson, "tracks" to ae.tracksJson,
                        "st" to "ok", "tries" to 0
                    )
                )
            }
            rebuildModel()
            return@withContext true
        }
        false
    }

    suspend fun openOrCreateReleaseAlbum(item: ReleaseItem): String? = withContext(Dispatchers.IO) {
        val targetId = when (item.src) {
            "sp" -> item.sid.ifBlank { item.id.removePrefix("sp:") }
            "dz" -> item.id
            else -> {
                // Resolve Apple Music release to Spotify or Deezer album ID so it opens natively in Solco
                val spCfg = _state.value.spotifyConfig
                val artist = item.artists.firstOrNull().orEmpty()
                // Prefer direct Deezer album lookup first (zero-auth & accurate for albums)
                val directDzAlId = runCatching { musicApi.searchDeezerAlbumId(artist, item.title) }.getOrNull()
                if (directDzAlId != null) {
                    runCatching { musicApi.getDeezerAlbum(directDzAlId) }.getOrNull()?.let {
                        persistFullAlbum(it); rebuildModel(); return@withContext it.id
                    }
                }
                if (spCfg.id.isNotBlank() && spCfg.secret.isNotBlank()) {
                    val cands = runCatching { musicApi.searchSpotifyTracks(spCfg, artist, item.title, item.title) }
                        .getOrDefault(emptyList())
                    val alId = cands.firstOrNull()?.albumId
                    if (alId != null) {
                        runCatching { musicApi.getSpotifyAlbum(spCfg, alId) }.getOrNull()?.let {
                            persistFullAlbum(it); rebuildModel(); return@withContext it.id
                        }
                    }
                }
                val dzCands = runCatching { musicApi.searchDeezerTracks(artist, item.title, item.title) }
                    .getOrDefault(emptyList())
                val dzAlId = dzCands.firstOrNull()?.albumId
                if (dzAlId != null) {
                    runCatching { musicApi.getDeezerAlbum(dzAlId) }.getOrNull()?.let {
                        persistFullAlbum(it); rebuildModel(); return@withContext it.id
                    }
                }
                return@withContext null
            }
        }
        if (!albumsMap.containsKey(targetId)) {
            val now = System.currentTimeMillis()
            val stubArtists = item.artists.filter { it.isNotBlank() }
                .map { TextNormalizer.syntheticArtistId(it) to it }
            val stub = AlbumEntity(
                id = targetId,
                name = item.title,
                type = item.type,
                total = item.tracks,
                date = item.date,
                img = item.img,
                artistsJson = encodePairs(stubArtists),
                tracksJson = "[]",
                st = "stub",
                tries = 0,
                u = now
            )
            albumsMap[targetId] = stub.toRecord()
            dao.upsertAlbums(listOf(stub))
            rebuildModel()
        }
        ensureAlbumLoaded(targetId)
        targetId
    }

    private suspend fun persistMatchedTrackAndAlbum(rawMatch: MatchedTrackResult) {
        val m = if (rawMatch.source == "dz" && rawMatch.trackId.startsWith("dz:") && rawMatch.trackArtists.size <= 1) {
            val fullDz = runCatching { musicApi.getDeezerTrack(rawMatch.trackId) }.getOrNull()
            if (fullDz != null && fullDz.trackArtists.size > rawMatch.trackArtists.size) {
                rawMatch.copy(
                    trackArtists = fullDz.trackArtists,
                    isrc = rawMatch.isrc ?: fullDz.isrc,
                    durMs = if (rawMatch.durMs > 0L) rawMatch.durMs else fullDz.durMs
                )
            } else rawMatch
        } else rawMatch

        val now = System.currentTimeMillis()
        val artistsJson = encodePairs(m.trackArtists)
        val te = TrackEntity(
            id = m.trackId, name = m.title, album = m.albumId, dur = m.durMs, isrc = m.isrc,
            artistsJson = artistsJson, hintJson = null, st = "ok", disc = m.disc, num = m.trackNum, tries = 0, u = now
        )
        tracksMap[m.trackId] = te.toRecord()
        dao.upsertTracks(listOf(te))
        writeAndSync(
            "tracks", m.trackId,
            mapOf(
                "id" to m.trackId, "name" to m.title, "album" to m.albumId, "dur" to m.durMs,
                "isrc" to m.isrc, "artists" to artistsJson, "hint" to null, "st" to "ok",
                "disc" to m.disc, "num" to m.trackNum, "tries" to 0
            )
        )

        // Ensure artists exist
        for ((aid, aname) in (m.trackArtists + m.albumArtists).distinctBy { it.first }) {
            if (!artistsMap.containsKey(aid)) {
                val ae = ArtistEntity(aid, aname, null, "stub", 0, now)
                artistsMap[aid] = ae.toRecord()
                dao.upsertArtists(listOf(ae))
                writeAndSync("artists", aid, mapOf("id" to aid, "name" to aname, "img" to null, "st" to "stub", "tries" to 0))
            }
        }

        // Load full album if missing so tracklist & album counts work immediately
        val alId = m.albumId
        if (!alId.isNullOrBlank() && albumsMap[alId]?.st != "ok") {
            val spCfg = _state.value.spotifyConfig
            val full = when {
                m.source == "sp" && spCfg.id.isNotBlank() && spCfg.secret.isNotBlank() ->
                    runCatching { musicApi.getSpotifyAlbum(spCfg, alId) }.getOrNull()
                m.source == "dz" -> runCatching { musicApi.getDeezerAlbum(alId) }.getOrNull()
                else -> null
            }
            if (full != null) {
                persistFullAlbum(full)
            } else {
                val curAl = albumsMap[alId]
                val existingIds = curAl?.tracksJson?.let { tj ->
                    runCatching { json.parseToJsonElement(tj).jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull } }.getOrDefault(emptyList())
                }.orEmpty()
                val mergedIds = (existingIds + m.trackId).distinct()
                val alArtJson = if (curAl != null && curAl.artistsJson.length > 4) curAl.artistsJson else encodePairs(m.albumArtists)
                val alTracksJson = buildJsonArray { mergedIds.forEach { add(JsonPrimitive(it)) } }.toString()
                val bestTotal = maxOf(curAl?.total ?: 0, m.albumTotal ?: 0, mergedIds.size)
                val ae = AlbumEntity(
                    id = alId,
                    name = curAl?.name?.takeIf { it.isNotBlank() && it != "…" } ?: (m.albumName ?: m.title),
                    type = curAl?.type?.ifBlank { m.albumType } ?: m.albumType,
                    total = bestTotal,
                    date = curAl?.date?.ifBlank { m.albumDate } ?: m.albumDate,
                    img = curAl?.img ?: m.albumImg,
                    artistsJson = alArtJson,
                    tracksJson = alTracksJson,
                    st = "part",
                    tries = 0,
                    u = now
                )
                albumsMap[alId] = ae.toRecord()
                dao.upsertAlbums(listOf(ae))
                writeAndSync(
                    "albums", alId,
                    mapOf(
                        "id" to alId, "name" to ae.name, "type" to ae.type, "total" to ae.total,
                        "date" to ae.date, "img" to ae.img, "artists" to alArtJson, "tracks" to alTracksJson,
                        "st" to "part", "tries" to 0
                    )
                )
            }
        }
    }

    private suspend fun persistFullAlbum(full: FullAlbumResult) {
        val now = System.currentTimeMillis()
        val trackEntities = mutableListOf<TrackEntity>()
        val artistEntities = mutableListOf<ArtistEntity>()
        val seenNewArtists = HashSet<String>()

        fun collectArtist(aid: String, aname: String) {
            if (aid.isBlank() || aname.isBlank()) return
            val cur = artistsMap[aid]
            if ((cur == null || cur.name == "…" || cur.name == "?") && seenNewArtists.add(aid)) {
                val ae = ArtistEntity(aid, aname, cur?.img, cur?.st ?: "stub", 0, now)
                artistsMap[aid] = ae.toRecord()
                artistEntities.add(ae)
            }
        }

        for ((aid, aname) in full.artists) collectArtist(aid, aname)

        for (t in full.tracks) {
            for ((aid, aname) in t.trackArtists) collectArtist(aid, aname)
            val existingRec = tracksMap[t.trackId]
            val existingArtists = existingRec?.artistsJson
            val existingCount = existingArtists?.let { ModelEngine.parseArtistsList(it).size } ?: 0
            val aj = if (existingCount > t.trackArtists.size && !existingArtists.isNullOrBlank()) {
                existingArtists
            } else {
                encodePairs(t.trackArtists)
            }
            val finalDur = if (t.durMs > 0L) t.durMs else (existingRec?.dur ?: 0L)
            val finalIsrc = t.isrc?.takeIf { it.isNotBlank() } ?: existingRec?.isrc
            val te = TrackEntity(t.trackId, t.title, full.id, finalDur, finalIsrc, aj, null, "ok", t.disc, t.trackNum, 0, now)
            tracksMap[t.trackId] = te.toRecord()
            trackEntities.add(te)
        }
        if (artistEntities.isNotEmpty()) {
            dao.upsertArtists(artistEntities)
            batchWriteAndSync("artists", artistEntities.map { ae ->
                ae.id to mapOf("id" to ae.id, "name" to ae.name, "img" to ae.img, "st" to ae.st, "tries" to 0)
            })
        }
        if (trackEntities.isNotEmpty()) {
            dao.upsertTracks(trackEntities)
            batchWriteAndSync("tracks", trackEntities.map { te ->
                te.id to mapOf(
                    "id" to te.id, "name" to te.name, "album" to te.album, "dur" to te.dur,
                    "isrc" to te.isrc, "artists" to te.artistsJson, "hint" to null, "st" to "ok",
                    "disc" to te.disc, "num" to te.num, "tries" to 0
                )
            })
        }

        val alArtJson = encodePairs(full.artists)
        val alTracksJson = buildJsonArray { full.tracks.forEach { add(JsonPrimitive(it.trackId)) } }.toString()
        val ae = AlbumEntity(full.id, full.name, full.type, full.total, full.date, full.img, alArtJson, alTracksJson, "ok", 0, now)
        albumsMap[full.id] = ae.toRecord()
        dao.upsertAlbums(listOf(ae))
        writeAndSync(
            "albums", full.id,
            mapOf(
                "id" to full.id, "name" to full.name, "type" to full.type, "total" to full.total,
                "date" to full.date, "img" to full.img, "artists" to alArtJson, "tracks" to alTracksJson,
                "st" to "ok", "tries" to 0
            )
        )
    }

    // ==================== FULL-CATALOG RELEASES SCANNER (FIXES ALL MISSING RELEASES) ====================

    /**
     * Scans ALL listened canonical artists (never stops at a fixed limit!),
     * uses Spotify (including appears_on featurings) + Deezer + non-truncating Apple Music fallback,
     * and persists every discovered release in Room so reopening is instant.
     */
    suspend fun scanReleases(force: Boolean = false) = withContext(Dispatchers.IO) {
        if (!releaseMutex.tryLock()) return@withContext
        try {
            val prevScan = _state.value.releaseScan
            val thirtyMinMs = 30L * 60_000L
            if (!force && prevScan.lastRunMs > 0L &&
                System.currentTimeMillis() - prevScan.lastRunMs < thirtyMinMs &&
                _state.value.releases.isNotEmpty()
            ) {
                return@withContext
            }

            val today = MusicApiClients.todayDate()
            val sinceDate = MusicApiClients.daysAgoDate(7)
            val model = _state.value.model
            val stats = _state.value.statsAll

            // Scan ALL canonical artists ordered by listening count (never truncated!)
            val allArtists = stats.artist.entries
                .sortedByDescending { it.value.plays }
                .mapNotNull { (aid, _) ->
                    val art = model.artists[aid] ?: return@mapNotNull null
                    if (art.name.isBlank() || art.name == "…" || art.name == "?") return@mapNotNull null
                    art
                }

            if (allArtists.isEmpty()) return@withContext

            val spCfg = _state.value.spotifyConfig
            val useSpotify = spCfg.id.isNotBlank() && spCfg.secret.isNotBlank()
            val sourceLabel = if (useSpotify) "Spotify + Deezer" else "Deezer + Apple Music"

            _state.update {
                it.copy(
                    releaseScan = ReleaseScanState(
                        scanning = true,
                        done = 0,
                        total = allArtists.size,
                        phase = "Scansione di tutti i ${allArtists.size} artisti…",
                        source = sourceLabel,
                        lastRunMs = prevScan.lastRunMs,
                        error = null
                    )
                )
            }

            // Load persisted artist ID maps
            val spMap = kvMap["spotify.map"]?.vJson?.let {
                runCatching { json.decodeFromString<Map<String, String>>(it) }.getOrNull()
            }?.toMutableMap() ?: mutableMapOf()
            val dzMap = kvMap["deezer.map"]?.vJson?.let {
                runCatching { json.decodeFromString<Map<String, String>>(it) }.getOrNull()
            }?.toMutableMap() ?: mutableMapOf()

            // Merge into existing cached releases
            val itemsByDedupKey = LinkedHashMap<String, ReleaseItem>()
            for (rel in _state.value.releases) {
                if (rel.date >= MusicApiClients.daysAgoDate(14)) {
                    val dk = releaseDedupKey(rel)
                    itemsByDedupKey[dk] = rel
                }
            }

            fun mergeRelease(rel: ReleaseItem) {
                val dk = releaseDedupKey(rel)
                val prev = itemsByDedupKey[dk]
                if (prev == null) {
                    itemsByDedupKey[dk] = rel
                } else {
                    val mergedBy = (prev.by + rel.by).distinct()
                    val bestImg = prev.img ?: rel.img
                    val preferNew = prev.src != "sp" && rel.src == "sp"
                    itemsByDedupKey[dk] = (if (preferNew) rel else prev).copy(by = mergedBy, img = bestImg)
                }
            }

            var spMapDirty = false
            var dzMapDirty = false

            try {
                allArtists.forEachIndexed { idx, art ->
                    _state.update {
                        it.copy(
                            releaseScan = it.releaseScan.copy(
                                done = idx + 1,
                                phase = "${art.name} (${idx + 1}/${allArtists.size})"
                            )
                        )
                    }

                    var foundForArtist = false
                    if (useSpotify) {
                        val spId = when {
                            TextNormalizer.isSpotifyId(art.id) -> art.id
                            art.aliases.any { TextNormalizer.isSpotifyId(it) } -> art.aliases.first { TextNormalizer.isSpotifyId(it) }
                            !spMap[art.id].isNullOrBlank() && spMap[art.id] != "0" -> spMap[art.id]
                            else -> {
                                val resolved = try {
                                    musicApi.findSpotifyArtistId(spCfg, art.name)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    null
                                }
                                if (resolved != null) {
                                    spMap[art.id] = resolved
                                    spMapDirty = true
                                }
                                resolved
                            }
                        }
                        if (!spId.isNullOrBlank()) {
                            val rels = try {
                                musicApi.getSpotifyArtistReleases(spCfg, spId, art.name, sinceDate, today)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                null
                            }
                            if (rels != null && rels.isNotEmpty()) {
                                rels.forEach(::mergeRelease)
                                foundForArtist = true
                            }
                        }
                    }

                    // Always fall back to Deezer if Spotify failed, returned nothing, or isn't configured!
                    if (!foundForArtist) {
                        val dzNumeric = when {
                            art.id.startsWith("dz:") -> art.id.removePrefix("dz:")
                            art.aliases.any { it.startsWith("dz:") } -> art.aliases.first { it.startsWith("dz:") }.removePrefix("dz:")
                            !dzMap[art.id].isNullOrBlank() -> dzMap[art.id]
                            else -> {
                                val resolved = try {
                                    musicApi.findDeezerArtistId(art.name)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    null
                                }
                                if (resolved != null) {
                                    dzMap[art.id] = resolved
                                    dzMapDirty = true
                                }
                                resolved
                            }
                        }
                        if (!dzNumeric.isNullOrBlank()) {
                            val rels = try {
                                musicApi.getDeezerArtistReleases(dzNumeric, art.name, sinceDate, today)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                emptyList()
                            }
                            rels.forEach(::mergeRelease)
                        }
                    }

                    // Periodically flush progress to Room + UI every 15 artists so UI updates live!
                    if ((idx + 1) % 15 == 0 || idx == allArtists.lastIndex) {
                        val snapshot = itemsByDedupKey.values
                            .distinctBy { it.id }
                            .sortedWith(compareByDescending<ReleaseItem> { it.date }.thenByDescending { it.tracks })
                        dao.upsertReleases(snapshot.map {
                            ReleaseCacheEntity(it.id, json.encodeToString(it), it.date, it.seen)
                        })
                        _state.update { it.copy(releases = snapshot) }
                    }
                }

                val finalSnapshot = itemsByDedupKey.values
                    .distinctBy { it.id }
                    .sortedWith(compareByDescending<ReleaseItem> { it.date }.thenByDescending { it.tracks })
                dao.clearReleases()
                if (finalSnapshot.isNotEmpty()) {
                    dao.upsertReleases(finalSnapshot.map {
                        ReleaseCacheEntity(it.id, json.encodeToString(it), it.date, it.seen)
                    })
                }
                if (spMapDirty) putKv("spotify.map", json.encodeToString(spMap))
                if (dzMapDirty) putKv("deezer.map", json.encodeToString(dzMap))

                _state.update {
                    it.copy(
                        releases = finalSnapshot,
                        releaseScan = it.releaseScan.copy(
                            scanning = false,
                            phase = "Completato (${allArtists.size} artisti controllati)",
                            lastRunMs = System.currentTimeMillis()
                        )
                    )
                }
            } catch (e: CancellationException) {
                _state.update { it.copy(releaseScan = it.releaseScan.copy(scanning = false)) }
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        releaseScan = it.releaseScan.copy(
                            scanning = false,
                            error = e.message ?: "Errore scansione uscite"
                        )
                    )
                }
            }
        } finally {
            releaseMutex.unlock()
        }
    }

    private fun releaseDedupKey(rel: ReleaseItem): String {
        val primaryArt = TextNormalizer.norm(rel.artists.firstOrNull() ?: rel.by.firstOrNull())
        val cleanTitle = TextNormalizer.cleanAlbumTitle(rel.title)
        return "$primaryArt|$cleanTitle"
    }

    // ==================== SPOTIFY STREAMING HISTORY IMPORT ====================

    suspend fun importSpotifyFiles(uris: List<Uri>): ImportSummary = withContext(Dispatchers.IO) {
        val jsonTexts = mutableListOf<Pair<String, String>>()
        for (uri in uris) {
            val displayName = runCatching {
                context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull() ?: uri.lastPathSegment.orEmpty()

            context.contentResolver.openInputStream(uri)?.use { rawStream ->
                val bis = java.io.BufferedInputStream(rawStream)
                bis.mark(4)
                val b0 = bis.read()
                val b1 = bis.read()
                bis.reset()
                val isZip = (b0 == 0x50 && b1 == 0x4B) || displayName.endsWith(".zip", ignoreCase = true)
                if (isZip) {
                    ZipInputStream(bis).use { zis ->
                        var entry = zis.nextEntry
                        while (entry != null) {
                            val en = entry.name.substringAfterLast('/')
                            if (!entry.isDirectory && en.endsWith(".json", ignoreCase = true) &&
                                Regex("(Streaming_History_Audio|StreamingHistory_music|StreamingHistory\\d)", RegexOption.IGNORE_CASE).containsMatchIn(en)
                            ) {
                                jsonTexts.add(en to zis.bufferedReader().readText())
                            }
                            entry = zis.nextEntry
                        }
                    }
                } else {
                    jsonTexts.add(displayName to bis.bufferedReader().readText())
                }
            }
        }

        var total = 0
        var shortCnt = 0
        var podcastCnt = 0
        var kept = 0
        val nowMs = System.currentTimeMillis()
        val newNames = mutableListOf<NameEntity>()
        val newTrackHints = LinkedHashMap<String, TrackEntity>()
        data class ImportedRow(val ts: Long, val ms: Long, val ref: String, val fromExtended: Boolean)
        val importedRows = mutableListOf<ImportedRow>()

        for ((_, text) in jsonTexts) {
            val arr = runCatching { json.parseToJsonElement(text).jsonArray }.getOrNull() ?: continue
            for (el in arr) {
                val o = el as? JsonObject ?: continue
                total++
                // Extended Streaming History format (`Streaming_History_Audio_*.json`)
                if (o.containsKey("ts") && o.containsKey("ms_played")) {
                    val trName = o["master_metadata_track_name"]?.jsonPrimitive?.contentOrNull
                    if (trName.isNullOrBlank()) {
                        podcastCnt++; continue
                    }
                    val ms = o["ms_played"]?.jsonPrimitive?.longOrNull ?: 0L
                    if (ms < ModelEngine.MIN_PLAY_MS) { shortCnt++; continue }
                    val tsIso = o["ts"]?.jsonPrimitive?.contentOrNull ?: continue
                    val tsSec = runCatching { Instant.parse(tsIso).epochSecond }.getOrNull() ?: continue
                    val arName = o["master_metadata_album_artist_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val alName = o["master_metadata_album_album_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val uriStr = o["spotify_track_uri"]?.jsonPrimitive?.contentOrNull
                    val tid = TextNormalizer.extractSpotifyId(uriStr, "track")
                    val ref = if (tid != null) {
                        // Seed rich metadata hint right away so newly imported (or previously empty stub) tracks NEVER lose album info
                        val existingTr = tracksMap[tid]
                        val needsHint = existingTr == null ||
                            (existingTr.st == "stub" && (existingTr.hintJson.isNullOrBlank() || existingTr.name == "…" || existingTr.name == "?"))
                        if (needsHint && !newTrackHints.containsKey(tid)) {
                            val hintJson = buildJsonObject {
                                if (arName.isNotBlank()) put("an", arName)
                                if (alName.isNotBlank()) put("al", alName)
                            }.toString()
                            val te = TrackEntity(
                                id = tid, name = trName, album = existingTr?.album, dur = existingTr?.dur ?: 0L, isrc = existingTr?.isrc,
                                artistsJson = existingTr?.artistsJson ?: "[]", hintJson = hintJson, st = "stub", disc = 1, num = 0, tries = 0, u = nowMs
                            )
                            newTrackHints[tid] = te
                        }
                        tid
                    } else {
                        val nk = TextNormalizer.nameKey(arName, trName, alName)
                        val nid = TextNormalizer.nameIdHash(nk)
                        if (!namesMap.containsKey(nid)) {
                            val ne = NameEntity(nid, nk, arName, trName, alName, null, "new", 0, 0L, nowMs)
                            namesMap[nid] = ne.toRecord()
                            newNames.add(ne)
                        }
                        "#$nid"
                    }
                    importedRows.add(ImportedRow(tsSec, ms, ref, fromExtended = true))
                    kept++
                } else if (o.containsKey("endTime") && o.containsKey("msPlayed")) {
                    // Account data StreamingHistory format (handles both "YYYY-MM-DD HH:mm" and "YYYY-MM-DD HH:mm:ss")
                    val ms = o["msPlayed"]?.jsonPrimitive?.longOrNull ?: 0L
                    if (ms < ModelEngine.MIN_PLAY_MS) { shortCnt++; continue }
                    val endTime = o["endTime"]?.jsonPrimitive?.contentOrNull?.trim() ?: continue
                    val normalizedIso = endTime.replace(" ", "T").let { s ->
                        when {
                            s.endsWith("Z") -> s
                            s.length == 16 -> "${s}:00Z"
                            else -> "${s}Z"
                        }
                    }
                    val tsSec = runCatching { Instant.parse(normalizedIso).epochSecond }.getOrNull() ?: continue
                    val ar = o["artistName"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val tr = o["trackName"]?.jsonPrimitive?.contentOrNull ?: continue
                    val nk = TextNormalizer.nameKey(ar, tr, "")
                    val nid = TextNormalizer.nameIdHash(nk)
                    if (!namesMap.containsKey(nid)) {
                        val ne = NameEntity(nid, nk, ar, tr, "", null, "new", 0, 0L, nowMs)
                        namesMap[nid] = ne.toRecord()
                        newNames.add(ne)
                    }
                    importedRows.add(ImportedRow(tsSec, ms, "#$nid", fromExtended = false))
                    kept++
                }
            }
        }

        if (newNames.isNotEmpty()) {
            dao.upsertNames(newNames)
        }
        val trackList = newTrackHints.values.toList()
        if (trackList.isNotEmpty()) {
            trackList.forEach { tracksMap[it.id] = it.toRecord() }
            dao.upsertTracks(trackList)
        }

        // Gather all existing Spotify rows so Extended Streaming History cleanly replaces overlapping basic `#nid` rows
        // (matching original Solco behavior — prevents double counting & double hours when upgrading from basic to extended!)
        val existingSpRows = mutableListOf<Triple<Long, Long, String>>()
        for (c in chunksMap.values) {
            if (c.src != "sp" && !c.id.startsWith("sp:")) continue
            val arr = runCatching { json.parseToJsonElement(c.dataJson).jsonArray }.getOrNull() ?: continue
            for (el in arr) {
                val r = el as? JsonArray ?: continue
                val ts = r.getOrNull(0)?.jsonPrimitive?.longOrNull ?: continue
                val ms = r.getOrNull(1)?.jsonPrimitive?.longOrNull ?: 0L
                val ref = r.getOrNull(2)?.jsonPrimitive?.contentOrNull ?: continue
                existingSpRows.add(Triple(ts, ms, ref))
            }
        }

        fun extRangeFromTriples(rows: List<Triple<Long, Long, String>>): Pair<Long, Long>? {
            var lo = Long.MAX_VALUE; var hi = Long.MIN_VALUE
            for (r in rows) {
                if (!r.third.startsWith("#")) {
                    if (r.first < lo) lo = r.first
                    if (r.first > hi) hi = r.first
                }
            }
            return if (lo <= hi) lo to hi else null
        }

        val newExtRange = extRangeFromTriples(importedRows.map { Triple(it.ts, it.ms, it.ref) })
        val oldExtRange = extRangeFromTriples(existingSpRows)
        fun inRange(ts: Long, range: Pair<Long, Long>?) = range != null && ts in range.first..range.second

        // Track (ts, ms) keys of newly imported basic `#nid` rows so re-importing an enriched JSON
        // (e.g. with full featuring artists) cleanly replaces the old `#nid` row at the exact same timestamp!
        val importedBasicTsMs = HashSet<String>()
        for (r in importedRows) {
            if (r.ref.startsWith("#")) importedBasicTsMs.add("${r.ts}|${r.ms}")
        }

        val byMonth = LinkedHashMap<String, MutableList<Triple<Long, Long, String>>>()
        val dedupKeys = HashSet<String>()
        val touchedMonths = HashSet<String>()
        val ymFmt = DateTimeFormatter.ofPattern("yyyy-MM")

        fun addRow(row: Triple<Long, Long, String>) {
            val key = "${row.first}|${row.second}|${row.third}"
            if (!dedupKeys.add(key)) return
            val ym = Instant.ofEpochSecond(row.first).atZone(ZoneId.of("UTC")).format(ymFmt)
            byMonth.getOrPut(ym) { mutableListOf() }.add(row)
        }

        for (r in existingSpRows) {
            val isExt = !r.third.startsWith("#")
            val replacedByNewBasic = !isExt && "${r.first}|${r.second}" in importedBasicTsMs
            if (isExt || (!inRange(r.first, newExtRange) && !replacedByNewBasic)) {
                addRow(r)
            } else {
                // Month had a basic row superseded by extended history or updated basic JSON -> mark for rewrite
                touchedMonths.add(Instant.ofEpochSecond(r.first).atZone(ZoneId.of("UTC")).format(ymFmt))
            }
        }
        for (r in importedRows) {
            val isExt = !r.ref.startsWith("#")
            // Keep ALL extended rows (including local `#nid` files from Extended Streaming History!)
            // and keep basic rows outside existing extended range.
            if (isExt || r.fromExtended || !inRange(r.ts, oldExtRange)) {
                addRow(Triple(r.ts, r.ms, r.ref))
                touchedMonths.add(Instant.ofEpochSecond(r.ts).atZone(ZoneId.of("UTC")).format(ymFmt))
            }
        }

        val chunksToSync = mutableListOf<Pair<String, Map<String, Any?>>>()
        for (ym in touchedMonths) {
            val merged = byMonth[ym] ?: mutableListOf()
            merged.sortBy { it.first }
            val chunkId = "sp:$ym"
            val dataStr = buildJsonArray {
                for ((ts, ms, ref) in merged) {
                    add(buildJsonArray { add(JsonPrimitive(ts)); add(JsonPrimitive(ms)); add(JsonPrimitive(ref)) })
                }
            }.toString()
            val ce = ChunkEntity(chunkId, "sp", dataStr, merged.size, nowMs)
            chunksMap[chunkId] = ce.toRecord()
            dao.upsertChunks(listOf(ce))
            chunksToSync.add(chunkId to mapOf("id" to chunkId, "src" to "sp", "data" to dataStr, "n" to merged.size))
        }

        // Rebuild local model IMMEDIATELY so user sees imported plays right away before cloud upload finishes!
        rebuildModel()

        if (newNames.isNotEmpty()) {
            batchWriteAndSync("names", newNames.map { ne ->
                ne.id to mapOf(
                    "id" to ne.id, "k" to ne.k, "artist" to ne.artist, "track" to ne.track,
                    "album" to ne.album, "tid" to null, "st" to "new", "tries" to 0, "nt" to 0L
                )
            })
        }
        if (trackList.isNotEmpty()) {
            batchWriteAndSync("tracks", trackList.map { te ->
                te.id to mapOf(
                    "id" to te.id, "name" to te.name, "album" to te.album, "dur" to te.dur, "isrc" to te.isrc,
                    "artists" to te.artistsJson, "hint" to te.hintJson, "st" to te.st, "disc" to te.disc, "num" to te.num, "tries" to te.tries
                )
            })
        }
        for ((chunkId, fields) in chunksToSync) {
            writeAndSync("chunks", chunkId, fields)
        }

        ImportSummary(jsonTexts.size, total, kept, shortCnt, podcastCnt)
    }

    // ==================== MANUAL SEARCH FOR PENDING TRACKS ====================

    suspend fun searchTrackCandidates(artist: String, track: String, album: String = ""): List<MatchedTrackResult> =
        withContext(Dispatchers.IO) {
            val spCfg = _state.value.spotifyConfig
            val out = LinkedHashMap<String, MatchedTrackResult>()
            if (spCfg.id.isNotBlank() && spCfg.secret.isNotBlank()) {
                runCatching { musicApi.searchSpotifyTracks(spCfg, artist, track, album) }
                    .getOrDefault(emptyList())
                    .forEach { out.putIfAbsent(it.trackId, it) }
            }
            runCatching { musicApi.searchDeezerTracks(artist, track, album) }
                .getOrDefault(emptyList())
                .forEach { out.putIfAbsent(it.trackId, it) }
            val aNorm = TextNormalizer.norm(artist)
            val tClean = TextNormalizer.cleanTrackTitle(track)
            val alClean = TextNormalizer.cleanAlbumTitle(album)
            out.values.sortedByDescending { musicApi.matchScore(it, aNorm, tClean, alClean) }
        }

    // ==================== JSON SERIALIZATION HELPERS ====================

    private fun encodePairs(pairs: List<Pair<String, String>>): String = buildJsonArray {
        for ((id, name) in pairs) {
            add(buildJsonArray { add(JsonPrimitive(id)); add(JsonPrimitive(name)) })
        }
    }.toString()

    private fun anyToJsonString(v: Any?): String = when (v) {
        null -> "null"
        is String -> v
        is Boolean -> v.toString()
        is Number -> v.toString()
        is List<*> -> buildJsonArray { v.forEach { add(anyToJsonElement(it)) } }.toString()
        is Map<*, *> -> buildJsonObject {
            v.forEach { (k, mv) -> if (k != null) put(k.toString(), anyToJsonElement(mv)) }
        }.toString()
        else -> v.toString()
    }

    private fun anyToJsonElement(v: Any?): kotlinx.serialization.json.JsonElement = when (v) {
        null -> kotlinx.serialization.json.JsonNull
        is String -> JsonPrimitive(v)
        is Boolean -> JsonPrimitive(v)
        is Number -> JsonPrimitive(v)
        is List<*> -> buildJsonArray { v.forEach { add(anyToJsonElement(it)) } }
        is Map<*, *> -> buildJsonObject {
            v.forEach { (k, mv) -> if (k != null) put(k.toString(), anyToJsonElement(mv)) }
        }
        else -> JsonPrimitive(v.toString())
    }

    private fun anyMapToJsonString(map: Map<String, Any?>): String = buildJsonObject {
        for ((k, v) in map) put(k, anyToJsonElement(v))
    }.toString()

    private fun jsonStringToAnyMap(raw: String): Map<String, Any?> {
        val obj = json.parseToJsonElement(raw).jsonObject
        return obj.mapValues { (_, v) -> jsonElementToAny(v) }
    }

    private fun jsonElementToAny(el: kotlinx.serialization.json.JsonElement): Any? = when (el) {
        is kotlinx.serialization.json.JsonNull -> null
        is JsonPrimitive -> when {
            el.isString -> el.content
            el.content == "true" -> true
            el.content == "false" -> false
            el.longOrNull != null -> el.longOrNull
            else -> el.content.toDoubleOrNull() ?: el.content
        }
        is JsonArray -> el.map { jsonElementToAny(it) }
        is JsonObject -> el.mapValues { (_, v) -> jsonElementToAny(v) }
    }
}
