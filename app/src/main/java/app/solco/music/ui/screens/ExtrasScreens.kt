package app.solco.music.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SportsKabaddi
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.solco.music.data.model.GoalRule
import app.solco.music.data.model.ResolvedSong
import app.solco.music.data.model.UnresolvedEntry
import app.solco.music.data.model.UwuTournament
import app.solco.music.data.remote.MatchedTrackResult
import app.solco.music.data.repository.ImportSummary
import app.solco.music.data.repository.SolcoUiSnapshot
import app.solco.music.domain.ModelEngine
import app.solco.music.domain.TextNormalizer
import app.solco.music.service.LocalScrobbleBus
import app.solco.music.service.ScrobblerPrefs
import app.solco.music.service.SolcoMediaListenerService
import app.solco.music.ui.SolcoViewModel
import app.solco.music.ui.components.CoverArt
import app.solco.music.ui.components.EmptyPlaceholder
import app.solco.music.ui.components.GlassCard
import app.solco.music.ui.components.PeriodChipRow
import app.solco.music.ui.components.formatDurationShort
import app.solco.music.ui.components.formatInt
import app.solco.music.ui.theme.SolcoColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.util.UUID

// ==================== TOP SCREEN ====================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TopScreen(
    state: SolcoUiSnapshot,
    vm: SolcoViewModel,
    onBack: () -> Unit,
    onNavigate: (String) -> Unit
) {
    var kind by rememberSaveable { mutableStateOf("artist") }
    var mode by rememberSaveable { mutableStateOf("mine") } // "mine", "auto"
    var maxTier by rememberSaveable { mutableIntStateOf(10) }
    var pickingTier by remember { mutableStateOf<Int?>(null) }
    var pickQuery by remember { mutableStateOf("") }

    val model = state.model
    val stats = state.statsAll

    fun canonicalize(id: String): String = when (kind) {
        "artist" -> model.artistCanon[id] ?: id
        "album" -> model.albumCanon[id] ?: id
        else -> model.songOf[id] ?: id
    }

    fun entityInfo(id: String): Triple<String, String?, Boolean>? = when (kind) {
        "artist" -> model.artists[model.artistCanon[id] ?: id]?.let { Triple(it.name, it.img, true) }
        "album" -> model.albums[model.albumCanon[id] ?: id]?.let { Triple(it.name, it.img, false) }
        else -> model.songs[model.songOf[id] ?: id]?.let { Triple(it.title, it.img, false) }
    }

    // Canonicalize & deduplicate userMap so deleted/aliased IDs don't waste cap slots
    val rawUserMap = state.topMap[kind].orEmpty()
    val canonicalUserByTier = remember(rawUserMap, model, kind) {
        val byTier = LinkedHashMap<Int, MutableList<Pair<String, List<String>>>>()
        val seenCanon = HashMap<String, Pair<Int, MutableList<String>>>()
        for ((rawId, tier) in rawUserMap) {
            val cid = canonicalize(rawId)
            if (entityInfo(cid) == null) continue
            val existing = seenCanon[cid]
            if (existing == null) {
                val rawKeys = mutableListOf(rawId)
                seenCanon[cid] = tier to rawKeys
                byTier.getOrPut(tier) { mutableListOf() }.add(cid to rawKeys)
            } else {
                existing.second.add(rawId)
            }
        }
        byTier
    }

    val autoRankedIds = remember(model, stats, kind) {
        when (kind) {
            "artist" -> stats.artist.entries
                .filter { model.artists[it.key]?.let { a -> a.name.isNotBlank() && a.name != "?" && a.name != "…" } == true }
                .sortedByDescending { it.value.plays }
                .map { it.key }
            "album" -> stats.album.entries
                .filter { model.albums[it.key]?.let { al -> al.aliasOf == null && al.total >= ModelEngine.ALBUM_MIN_TRACKS } == true }
                .sortedByDescending { it.value.totalPlays }
                .map { it.key }
            else -> stats.song.entries
                .filter { model.songs[it.key]?.let { s -> s.title.isNotBlank() && s.title != "?" && s.title != "…" } == true }
                .sortedByDescending { it.value.plays }
                .map { it.key }
        }
    }

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Indietro") }
            Column {
                Text("Top", style = MaterialTheme.typography.headlineMedium)
                Text(if (mode == "mine") "La tua classifica a fasce" else "Classifica automatica per ascolti", style = MaterialTheme.typography.bodyMedium)
            }
        }

        Row(modifier = Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("artist" to "Artisti", "album" to "Album", "track" to "Singoli").forEach { (k, lbl) ->
                FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(lbl) })
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(selected = mode == "mine", onClick = { mode = "mine" }, label = { Text("Mia Top") })
            FilterChip(selected = mode == "auto", onClick = { mode = "auto" }, label = { Text("Automatica") })
            listOf(10, 20, 50).forEach { sz ->
                FilterChip(selected = maxTier == sz, onClick = { maxTier = sz }, label = { Text("Top $sz") })
            }
        }

        val topListState = rememberLazyListState()
        var prevTopKey by remember { mutableStateOf<Triple<String, String, Int>?>(null) }
        LaunchedEffect(kind, mode, maxTier) {
            val k = Triple(kind, mode, maxTier)
            if (prevTopKey != null && prevTopKey != k) {
                topListState.scrollToItem(0)
            }
            prevTopKey = k
        }

        LazyColumn(
            state = topListState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 104.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val tiers = ModelEngine.TOP_TIERS.filter { it <= maxTier }
            items(tiers, key = { it }) { tier ->
                val cap = ModelEngine.TOP_CAPS[tier] ?: 1
                val itemsInTier: List<Pair<String, List<String>>> = if (mode == "auto") {
                    val start = tiers.filter { it < tier }.sumOf { ModelEngine.TOP_CAPS[it] ?: 0 }
                    autoRankedIds.drop(start).take(cap).map { it to listOf(it) }
                } else {
                    canonicalUserByTier[tier].orEmpty()
                }
                val tierColor = when (tier) {
                    1 -> SolcoColors.AccentGold
                    3 -> SolcoColors.AccentCyan
                    5 -> SolcoColors.AccentViolet
                    else -> SolcoColors.AccentPink
                }
                GlassCard(glowBorder = tier <= 3, accentColor = tierColor) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            if (tier == 1) "🏆 Top 1" else "Top $tier (${itemsInTier.size}/$cap)",
                            style = MaterialTheme.typography.titleMedium,
                            color = tierColor
                        )
                        if (mode == "mine" && itemsInTier.size < cap) {
                            TextButton(onClick = { pickingTier = tier; pickQuery = "" }) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text("Aggiungi")
                            }
                        }
                    }
                    if (itemsInTier.isEmpty()) {
                        Text("Fascia vuota", style = MaterialTheme.typography.labelSmall)
                    } else {
                        Spacer(Modifier.height(6.dp))
                        itemsInTier.forEach { (eid, rawKeys) ->
                            val info = entityInfo(eid) ?: return@forEach
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { onNavigate("$kind/$eid") }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CoverArt(url = info.second, name = info.first, size = 40.dp, round = info.third)
                                Text(info.first, modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (mode == "mine") {
                                    IconButton(
                                        onClick = { rawKeys.forEach { rk -> vm.setTopTier(kind, rk, null) } },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(Icons.Rounded.Close, contentDescription = "Rimuovi", tint = SolcoColors.TextMuted, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    pickingTier?.let { tier ->
        ModalBottomSheet(
            onDismissRequest = { pickingTier = null },
            containerColor = SolcoColors.BgSurface
        ) {
            val candidates = remember(autoRankedIds, pickQuery, kind, model) {
                val qNorm = TextNormalizer.norm(pickQuery)
                autoRankedIds.mapNotNull { id ->
                    val info = entityInfo(id) ?: return@mapNotNull null
                    if (qNorm.isNotEmpty() && !TextNormalizer.norm(info.first).contains(qNorm)) return@mapNotNull null
                    id to info
                }.take(40)
            }

            Column(modifier = Modifier.padding(16.dp)) {
                Text("Aggiungi a Top $tier", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = pickQuery,
                    onValueChange = { pickQuery = it },
                    placeholder = { Text("Cerca…") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                LazyColumn(
                    modifier = Modifier.height(340.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(candidates, key = { it.first }) { (id, info) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    vm.setTopTier(kind, id, tier)
                                    pickingTier = null
                                }
                                .padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CoverArt(url = info.second, name = info.first, size = 42.dp, round = info.third)
                            Text(info.first, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

// ==================== UWUFUFU TOURNAMENTS SCREEN ====================

private data class UwuEntityDisplay(
    val title: String,
    val subtitle: String,
    val img: String?,
    val round: Boolean
)

@Composable
fun UwuFufuScreen(
    state: SolcoUiSnapshot,
    vm: SolcoViewModel,
    onBack: () -> Unit
) {
    var activeId by rememberSaveable { mutableStateOf<String?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    // Optimistic local tournament copy prevents 1-frame flash on create and dropped rapid duel taps
    var optimisticActive by remember { mutableStateOf<UwuTournament?>(null) }

    BackHandler(enabled = creating || activeId != null) {
        if (creating) {
            creating = false
        } else {
            activeId = null
            optimisticActive = null
        }
    }

    val model = state.model
    val statsAll = state.statsAll

    fun resolveEntity(kind: String, id: String): UwuEntityDisplay = when (kind) {
        "artist" -> {
            val cid = model.artistCanon[id] ?: id
            val a = model.artists[cid]
            val st = statsAll.artist[cid]
            val sub = if (st != null) "${formatInt(st.plays)} ascolti · ${formatDurationShort(st.ms)}" else ""
            UwuEntityDisplay(a?.name ?: id, sub, a?.img, true)
        }
        "album" -> {
            val cid = model.albumCanon[id] ?: id
            val al = model.albums[cid]
            val st = statsAll.album[cid]
            val art = al?.artists?.joinToString(", ") { it.second }.orEmpty()
            val statsPart = if (st != null) "${formatInt(st.totalPlays)} ascolti · ${formatDurationShort(st.ms)}" else ""
            val sub = listOf(art, statsPart).filter { it.isNotBlank() }.joinToString(" · ")
            UwuEntityDisplay(al?.name ?: id, sub, al?.img, false)
        }
        else -> {
            val sid = model.songOf[id] ?: id
            val s = model.songs[sid]
            val st = statsAll.song[sid]
            val art = s?.artists?.joinToString(", ") { it.second }.orEmpty()
            val statsPart = if (st != null) "${formatInt(st.plays)} ascolti · ${formatDurationShort(st.ms)}" else ""
            val sub = listOf(art, statsPart).filter { it.isNotBlank() }.joinToString(" · ")
            UwuEntityDisplay(s?.title ?: id, sub, s?.img, false)
        }
    }

    if (creating) {
        var name by remember { mutableStateOf("") }
        var kind by remember { mutableStateOf("artist") }
        var period by remember { mutableStateOf("all") }
        var pickMode by remember { mutableStateOf("plays") } // "plays", "time", "random", "manual"
        var countText by remember { mutableStateOf("16") }
        var useAll by remember { mutableStateOf(false) }
        var filterArtistId by remember { mutableStateOf<String?>(null) }
        var artistSearch by remember { mutableStateOf("") }
        var manualSearch by remember { mutableStateOf("") }
        var manualSelected by remember { mutableStateOf<Set<String>>(emptySet()) }

        val pStats = remember(model, period) { vm.statsForPeriod(period) }

        // Clear artist filter & manual picks when switching category
        LaunchedEffect(kind) {
            filterArtistId = null
            artistSearch = ""
            manualSelected = emptySet()
        }

        val rankedArtistsForFilter = remember(model, pStats) {
            pStats.artist.entries
                .sortedByDescending { it.value.plays }
                .mapNotNull { (aid, _) -> model.artists[aid]?.takeIf { it.name.isNotBlank() && it.name != "?" && it.name != "…" } }
        }

        val allEligibleIds = remember(model, pStats, kind, pickMode, filterArtistId) {
            val base: List<Pair<String, Long>> = when (kind) {
                "artist" -> pStats.artist.entries.mapNotNull { (aid, st) ->
                    val a = model.artists[aid] ?: return@mapNotNull null
                    if (a.name.isBlank() || a.name == "?" || a.name == "…") return@mapNotNull null
                    aid to (if (pickMode == "time") st.ms else st.plays.toLong())
                }
                "album" -> pStats.album.entries.mapNotNull { (alId, st) ->
                    val al = model.albums[alId] ?: return@mapNotNull null
                    if (al.aliasOf != null || al.total < ModelEngine.ALBUM_MIN_TRACKS) return@mapNotNull null
                    if (filterArtistId != null && al.artists.none { it.first == filterArtistId }) return@mapNotNull null
                    alId to (if (pickMode == "time") st.ms else st.totalPlays.toLong())
                }
                else -> pStats.song.entries.mapNotNull { (sid, st) ->
                    val s = model.songs[sid] ?: return@mapNotNull null
                    if (s.title.isBlank() || s.title == "?" || s.title == "…") return@mapNotNull null
                    if (filterArtistId != null && s.artists.none { it.first == filterArtistId }) return@mapNotNull null
                    sid to (if (pickMode == "time") st.ms else st.plays.toLong())
                }
            }
            base.sortedByDescending { it.second }.map { it.first }
        }

        // Prune manualSelected whenever period or artist filter narrows the eligible pool
        LaunchedEffect(allEligibleIds) {
            if (manualSelected.isNotEmpty()) {
                val eligibleSet = allEligibleIds.toSet()
                val pruned = manualSelected.filterTo(LinkedHashSet()) { it in eligibleSet }
                if (pruned.size != manualSelected.size) manualSelected = pruned
            }
        }

        val requestedCount = countText.toIntOrNull()?.coerceAtLeast(2) ?: 16
        val effectiveCount = if (useAll) allEligibleIds.size else requestedCount.coerceAtMost(allEligibleIds.size)

        val previewPoolSize = if (pickMode == "manual") manualSelected.size else effectiveCount

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { creating = false }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Indietro") }
                Column {
                    Text("Nuovo torneo UwuFufu", style = MaterialTheme.typography.headlineMedium)
                    Text("Nessun limite di partecipanti!", style = MaterialTheme.typography.labelSmall, color = SolcoColors.AccentMint)
                }
            }

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Nome torneo") },
                placeholder = { Text("Es. Miglior album di sempre") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Text("Categoria", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("artist" to "Artisti", "album" to "Album", "track" to "Singoli / Brani").forEach { (k, l) ->
                    FilterChip(
                        selected = kind == k,
                        onClick = { kind = k },
                        label = { Text(l, fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = SolcoColors.AccentPink.copy(alpha = 0.24f),
                            selectedLabelColor = SolcoColors.TextPrimary
                        )
                    )
                }
            }

            Text("Periodo", style = MaterialTheme.typography.titleMedium)
            PeriodChipRow(selectedPeriod = period, years = model.years, onSelect = { period = it })

            // Optional Artist filter for Albums or Songs (e.g. "Tutti i brani di un artista")
            if (kind != "artist") {
                val filteredArtists = remember(artistSearch, rankedArtistsForFilter) {
                    val q = TextNormalizer.norm(artistSearch)
                    rankedArtistsForFilter.filter { q.isEmpty() || TextNormalizer.norm(it.name).contains(q) }.take(12)
                }
                Text("Filtra per artista (opzionale)", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = artistSearch,
                    onValueChange = { artistSearch = it },
                    placeholder = { Text("Cerca un artista (lascia vuoto = tutti)…", fontSize = 13.sp) },
                    trailingIcon = {
                        if (artistSearch.isNotEmpty() || filterArtistId != null) {
                            IconButton(onClick = { artistSearch = ""; filterArtistId = null }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Reset", tint = SolcoColors.TextMuted)
                            }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = filterArtistId == null,
                        onClick = { filterArtistId = null },
                        label = { Text("Tutti gli artisti", fontSize = 11.sp) }
                    )
                    filteredArtists.forEach { art ->
                        FilterChip(
                            selected = filterArtistId == art.id,
                            onClick = { filterArtistId = if (filterArtistId == art.id) null else art.id },
                            label = { Text(art.name, fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = SolcoColors.AccentCyan.copy(alpha = 0.22f),
                                selectedLabelColor = SolcoColors.AccentCyan
                            )
                        )
                    }
                }
            }

            Text("Come scegliere i partecipanti", style = MaterialTheme.typography.titleMedium)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    "plays" to "Più ascoltati",
                    "time" to "Più minuti",
                    "random" to "Casuali",
                    "manual" to "Scegli tu"
                ).forEach { (m, l) ->
                    FilterChip(
                        selected = pickMode == m,
                        onClick = { pickMode = m },
                        label = { Text(l, fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = SolcoColors.AccentViolet.copy(alpha = 0.24f),
                            selectedLabelColor = SolcoColors.TextPrimary
                        )
                    )
                }
            }

            if (pickMode != "manual") {
                Text("Quanti partecipanti? (qualsiasi numero, senza limite)", style = MaterialTheme.typography.titleMedium)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(8, 16, 32, 64, 128).forEach { n ->
                        val sel = !useAll && countText == n.toString()
                        FilterChip(
                            selected = sel,
                            onClick = { useAll = false; countText = n.toString() },
                            label = { Text("$n", fontSize = 12.sp) }
                        )
                    }
                    FilterChip(
                        selected = useAll,
                        onClick = { useAll = true },
                        label = { Text("Tutti (${formatInt(allEligibleIds.size)})", fontSize = 12.sp, fontWeight = FontWeight.Bold) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = SolcoColors.AccentMint.copy(alpha = 0.24f),
                            selectedLabelColor = SolcoColors.AccentMint
                        )
                    )
                }

                OutlinedTextField(
                    value = if (useAll) allEligibleIds.size.toString() else countText,
                    onValueChange = { raw ->
                        useAll = false
                        countText = raw.filter(Char::isDigit)
                    },
                    label = {
                        Text(
                            if (allEligibleIds.size >= 2) "Numero personalizzato (2 – ${formatInt(allEligibleIds.size)})"
                            else "Numero personalizzato (${formatInt(allEligibleIds.size)} disponibili)"
                        )
                    },
                    placeholder = { Text("Es. 25, 50, 100, 250…") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                // Unlimited free manual selection picker
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Selezionati: ${formatInt(manualSelected.size)}",
                        style = MaterialTheme.typography.titleMedium,
                        color = SolcoColors.AccentMint
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = { manualSelected = allEligibleIds.toSet() }) {
                            Text("Tutti", fontSize = 12.sp, color = SolcoColors.AccentCyan)
                        }
                        if (manualSelected.isNotEmpty()) {
                            TextButton(onClick = { manualSelected = emptySet() }) {
                                Text("Svuota", fontSize = 12.sp, color = SolcoColors.AccentCoral)
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = manualSearch,
                    onValueChange = { manualSearch = it },
                    placeholder = { Text("Cerca e spunta tutti quelli che vuoi…", fontSize = 13.sp) },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                val manualCandidates = remember(allEligibleIds, manualSearch, kind) {
                    val q = TextNormalizer.norm(manualSearch)
                    allEligibleIds.mapNotNull { id ->
                        val info = resolveEntity(kind, id)
                        if (q.isNotEmpty() && !TextNormalizer.norm(info.title).contains(q) && !TextNormalizer.norm(info.subtitle).contains(q)) {
                            return@mapNotNull null
                        }
                        id to info
                    }.take(80)
                }
                GlassCard(contentPadding = PaddingValues(8.dp)) {
                    LazyColumn(modifier = Modifier.height(260.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(manualCandidates, key = { it.first }) { (id, info) ->
                            val checked = id in manualSelected
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        manualSelected = if (checked) manualSelected - id else manualSelected + id
                                    }
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = {
                                        manualSelected = if (checked) manualSelected - id else manualSelected + id
                                    }
                                )
                                CoverArt(url = info.img, name = info.title, size = 36.dp, round = info.round)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(info.title, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (info.subtitle.isNotBlank()) {
                                        Text(info.subtitle, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Text(
                "Pronti ${formatInt(previewPoolSize)} partecipanti (${(previewPoolSize - 1).coerceAtLeast(0)} sfide totali)",
                style = MaterialTheme.typography.bodyMedium,
                color = SolcoColors.AccentCyan
            )

            Button(
                onClick = {
                    val finalPool = when (pickMode) {
                        "manual" -> manualSelected.toList()
                        "random" -> allEligibleIds.shuffled().take(effectiveCount)
                        else -> allEligibleIds.take(effectiveCount)
                    }
                    if (finalPool.size < 2) {
                        vm.showToast("Servono almeno 2 partecipanti")
                        return@Button
                    }
                    val id = UUID.randomUUID().toString().take(8)
                    val now = System.currentTimeMillis()
                    val artistLabel = filterArtistId?.let { model.artists[it]?.name }
                    val defaultName = buildString {
                        append("Torneo ")
                        append(if (kind == "artist") "Artisti" else if (kind == "album") "Album" else "Singoli")
                        if (!artistLabel.isNullOrBlank()) append(" · $artistLabel")
                        append(" (${finalPool.size})")
                    }
                    val t = UwuTournament(
                        id = id,
                        name = name.ifBlank { defaultName },
                        kind = kind,
                        seed = ModelEngine.buildBracketSeed(finalPool, shuffle = true),
                        picks = emptyList(),
                        created = now,
                        updated = now
                    )
                    optimisticActive = t
                    vm.saveTournament(t)
                    creating = false
                    activeId = id
                },
                modifier = Modifier.fillMaxWidth().height(50.dp),
                colors = ButtonDefaults.buttonColors(containerColor = SolcoColors.AccentPink)
            ) {
                Text("Inizia torneo", color = Color.White, fontWeight = FontWeight.ExtraBold)
            }
            Spacer(Modifier.height(90.dp))
        }
        return
    }

    val stateActive = activeId?.let { id -> state.tournaments.find { it.id == id } }
    val active = when {
        activeId == null -> null
        optimisticActive?.id == activeId && (stateActive == null || (optimisticActive?.updated ?: 0L) >= stateActive.updated) -> optimisticActive
        else -> stateActive
    }
    if (active != null) {
        val bracket = remember(active) { ModelEngine.evaluateBracket(active) }
        val participantsCount = remember(active.seed) { active.seed.count { it != null } }
        val totalMatches = (participantsCount - 1).coerceAtLeast(1)
        var confirmDelete by remember { mutableStateOf(false) }

        fun commitTournament(updated: UwuTournament) {
            optimisticActive = updated
            vm.saveTournament(updated)
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 100.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    IconButton(onClick = { activeId = null; optimisticActive = null }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Indietro")
                    }
                    Column {
                        Text(active.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            if (bracket.done) "Completato · $participantsCount in gara"
                            else "${ModelEngine.roundLabel(bracket.roundSize)} · Sfida ${bracket.matchNo}/${bracket.matchesInRound} · ${bracket.picksUsed}/$totalMatches",
                            style = MaterialTheme.typography.labelSmall,
                            color = SolcoColors.AccentPink
                        )
                    }
                }
                Row {
                    if (active.picks.isNotEmpty()) {
                        IconButton(onClick = {
                            commitTournament(active.copy(picks = active.picks.dropLast(1), updated = System.currentTimeMillis()))
                        }) {
                            Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = "Annulla", tint = SolcoColors.AccentCyan)
                        }
                    }
                    IconButton(onClick = { confirmDelete = true }) {
                        Icon(Icons.Rounded.Delete, contentDescription = "Elimina", tint = SolcoColors.AccentCoral)
                    }
                }
            }

            LinearProgressIndicator(
                progress = { (bracket.picksUsed.toFloat() / totalMatches.toFloat()).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)),
                color = SolcoColors.AccentPink,
                trackColor = SolcoColors.Border
            )

            if (bracket.done && bracket.champion != null) {
                val champ = resolveEntity(active.kind, bracket.champion)
                val runnerUpId = bracket.eliminatedAtSize.entries.firstOrNull { it.value == 2 }?.key
                val semiIds = bracket.eliminatedAtSize.entries.filter { it.value == 4 }.map { it.key }

                Column(
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    GlassCard(glowBorder = true, accentColor = SolcoColors.AccentGold, contentPadding = PaddingValues(24.dp)) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text("🏆 VINCITORE", color = SolcoColors.AccentGold, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                            CoverArt(url = champ.img, name = champ.title, size = 140.dp, round = champ.round, glow = true)
                            Text(champ.title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                            if (champ.subtitle.isNotBlank()) {
                                Text(champ.subtitle, style = MaterialTheme.typography.bodySmall, color = SolcoColors.TextSecondary, textAlign = TextAlign.Center)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = {
                                    commitTournament(active.copy(picks = emptyList(), updated = System.currentTimeMillis()))
                                }) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Rigioca")
                                }
                                Button(
                                    onClick = {
                                        val entrants = active.seed.filterNotNull()
                                        commitTournament(
                                            active.copy(
                                                seed = ModelEngine.buildBracketSeed(entrants, shuffle = true),
                                                picks = emptyList(),
                                                updated = System.currentTimeMillis()
                                            )
                                        )
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = SolcoColors.AccentPink)
                                ) {
                                    Icon(Icons.Rounded.Shuffle, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Rimescola", color = Color.White, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }

                    if (runnerUpId != null || semiIds.isNotEmpty()) {
                        GlassCard(contentPadding = PaddingValues(14.dp)) {
                            Text("Podio finale", style = MaterialTheme.typography.titleMedium, color = SolcoColors.AccentCyan)
                            Spacer(Modifier.height(8.dp))
                            runnerUpId?.let { rid ->
                                val r = resolveEntity(active.kind, rid)
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text("🥈", fontSize = 18.sp)
                                    CoverArt(url = r.img, name = r.title, size = 40.dp, round = r.round)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(r.title, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        if (r.subtitle.isNotBlank()) Text(r.subtitle, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                            semiIds.forEach { sid ->
                                val s = resolveEntity(active.kind, sid)
                                Spacer(Modifier.height(8.dp))
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text("🥉", fontSize = 18.sp)
                                    CoverArt(url = s.img, name = s.title, size = 36.dp, round = s.round)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(s.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        if (s.subtitle.isNotBlank()) Text(s.subtitle, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            } else if (bracket.a != null && bracket.b != null) {
                val entA = resolveEntity(active.kind, bracket.a)
                val entB = resolveEntity(active.kind, bracket.b)
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    DuelCard(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        name = entA.title,
                        subtitle = entA.subtitle,
                        img = entA.img,
                        round = entA.round,
                        accent = SolcoColors.AccentViolet,
                        onPick = {
                            commitTournament(active.copy(picks = active.picks + 0, updated = System.currentTimeMillis()))
                        }
                    )
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(SolcoColors.PrimaryGradient)
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                        ) {
                            Text("VS", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
                        }
                    }
                    DuelCard(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        name = entB.title,
                        subtitle = entB.subtitle,
                        img = entB.img,
                        round = entB.round,
                        accent = SolcoColors.AccentCyan,
                        onPick = {
                            commitTournament(active.copy(picks = active.picks + 1, updated = System.currentTimeMillis()))
                        }
                    )
                }
            }
        }

        if (confirmDelete) {
            AlertDialog(
                onDismissRequest = { confirmDelete = false },
                title = { Text("Eliminare il torneo?") },
                text = { Text("Questa azione rimuoverà \"${active.name}\".") },
                confirmButton = {
                    TextButton(onClick = {
                        vm.deleteTournament(active.id)
                        activeId = null
                        optimisticActive = null
                        confirmDelete = false
                    }) { Text("Elimina", color = SolcoColors.AccentCoral) }
                },
                dismissButton = {
                    TextButton(onClick = { confirmDelete = false }) { Text("Annulla") }
                }
            )
        }
        return
    }

    // Tournament list
    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Indietro") }
                Text("UwuFufu", style = MaterialTheme.typography.headlineMedium)
            }
            Button(
                onClick = { creating = true },
                colors = ButtonDefaults.buttonColors(containerColor = SolcoColors.AccentPink),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Nuovo", color = Color.White, fontWeight = FontWeight.Bold)
            }
        }

        if (state.tournaments.isEmpty()) {
            EmptyPlaceholder(
                icon = Icons.Rounded.SportsKabaddi,
                title = "Nessun torneo",
                subtitle = "Sfida quanti artisti, album o singoli vuoi 1 contro 1, senza limiti, finché ne resta uno.",
                actionLabel = "Crea torneo",
                onAction = { creating = true }
            )
        } else {
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 104.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(state.tournaments, key = { it.id }) { t ->
                    val b = remember(t) { ModelEngine.evaluateBracket(t) }
                    val champ = b.champion?.let { resolveEntity(t.kind, it) }
                    GlassCard(onClick = { activeId = t.id; optimisticActive = t }, glowBorder = b.done, accentColor = SolcoColors.AccentGold) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (champ != null) {
                                CoverArt(url = champ.img, name = champ.title, size = 50.dp, round = champ.round)
                            } else {
                                Box(
                                    modifier = Modifier.size(50.dp).clip(RoundedCornerShape(14.dp)).background(SolcoColors.AccentPink.copy(alpha = 0.2f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Rounded.SportsKabaddi, contentDescription = null, tint = SolcoColors.AccentPink)
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(t.name, fontWeight = FontWeight.Bold)
                                Text(
                                    if (b.done && champ != null) "🏆 ${champ.title}"
                                    else "${t.seed.count { it != null }} in gara · ${b.picksUsed} scelte fatte",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (b.done) SolcoColors.AccentGold else SolcoColors.TextSecondary
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DuelCard(
    modifier: Modifier,
    name: String,
    subtitle: String,
    img: String?,
    round: Boolean,
    accent: Color,
    onPick: () -> Unit
) {
    GlassCard(
        modifier = modifier,
        glowBorder = true,
        accentColor = accent,
        onClick = onPick
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            CoverArt(url = img, name = name, size = 112.dp, round = round, glow = true)
            Spacer(Modifier.height(12.dp))
            Text(name, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = SolcoColors.TextSecondary, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(4.dp))
            Text("Tocca per scegliere", style = MaterialTheme.typography.labelSmall, color = accent)
        }
    }
}

// ==================== PENDING ("DA COLLEGARE") SCREEN ====================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PendingScreen(
    state: SolcoUiSnapshot,
    vm: SolcoViewModel,
    onBack: () -> Unit
) {
    val entries = remember(state.model.unresolved) {
        state.model.unresolved.values.sortedByDescending { it.count }
    }
    var activeTab by rememberSaveable { mutableIntStateOf(0) } // 0 = Non collegati, 1 = Già collegati
    var selected by remember { mutableStateOf<UnresolvedEntry?>(null) }
    var searchResults by remember { mutableStateOf<List<MatchedTrackResult>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var customQuery by remember { mutableStateOf("") }
    var searchJob by remember { mutableStateOf<Job?>(null) }
    var pendingUnresTarget by remember { mutableStateOf<Pair<UnresolvedEntry, ResolvedSong>?>(null) }

    // Tab 1 ("Già collegati") state
    var linkedQuery by rememberSaveable { mutableStateOf("") }
    var showActiveMerges by rememberSaveable { mutableStateOf(false) }
    var selectedLinkedSource by remember { mutableStateOf<ResolvedSong?>(null) }
    var pendingSongMerge by remember { mutableStateOf<Pair<ResolvedSong, ResolvedSong>?>(null) }

    val scope = rememberCoroutineScope()

    val activeMerges = remember(state.mergeConfig, state.model) {
        state.mergeConfig.join.mapNotNull { pair ->
            if (pair.size < 2) null
            else {
                val tgtId = pair[0]
                val srcId = pair[1]
                val tgtTrack = state.model.tracks[tgtId]
                val srcTrack = state.model.tracks[srcId]
                val tgtSong = state.model.songs[state.model.songOf[tgtId] ?: tgtId]
                if (tgtTrack == null && srcTrack == null) null
                else Triple(
                    tgtId to srcId,
                    srcTrack?.name ?: srcId,
                    tgtSong?.title ?: tgtTrack?.name ?: tgtId
                )
            }
        }
    }

    val filteredLinkedSongs = remember(state.model.songs, state.model.albums, state.statsAll.song, linkedQuery) {
        val normQ = TextNormalizer.norm(linkedQuery)
        val qTokens = normQ.split(" ").filter { it.isNotBlank() }
        state.model.songs.values
            .asSequence()
            .filter { it.title.isNotBlank() && it.title != "?" && it.title != "…" }
            .filter { s ->
                if (qTokens.isEmpty()) true
                else {
                    val hay = buildString {
                        append(TextNormalizer.norm(s.title))
                        append(' ')
                        s.artists.forEach { append(TextNormalizer.norm(it.second)); append(' ') }
                        s.albums.forEach { aid ->
                            state.model.albums[aid]?.name?.let { append(TextNormalizer.norm(it)); append(' ') }
                        }
                    }
                    qTokens.all { it in hay }
                }
            }
            .sortedWith(
                compareByDescending<ResolvedSong> { s ->
                    if (normQ.isEmpty()) 0
                    else {
                        val nt = TextNormalizer.norm(s.title)
                        when {
                            nt == normQ -> 3
                            nt.startsWith(normQ) -> 2
                            normQ in nt -> 1
                            else -> 0
                        }
                    }
                }.thenByDescending { state.statsAll.song[it.id]?.plays ?: 0 }
                    .thenBy { it.title.lowercase() }
            )
            .take(120)
            .toList()
    }

    fun startsAsLocal(entry: UnresolvedEntry): Boolean =
        entry.artist.equals("File locale", true) ||
            entry.artist.equals("<unknown>", true) ||
            entry.artist.equals("unknown artist", true) ||
            entry.artist.equals("artista sconosciuto", true) ||
            entry.artist.equals("sconosciuto", true)

    fun launchCandidateSearch(targetNameId: String, artist: String, track: String, album: String) {
        searchJob?.cancel()
        searching = true
        searchJob = scope.launch {
            val res = runCatching { vm.searchCandidates(artist, track, album) }.getOrDefault(emptyList())
            if (selected?.nameId == targetNameId) {
                searchResults = res
                searching = false
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Indietro") }
                Column {
                    Text("Collega brani", style = MaterialTheme.typography.headlineMedium)
                    Text(
                        if (activeMerges.isEmpty()) "${formatInt(entries.size)} brani in attesa"
                        else "${formatInt(entries.size)} in attesa · ${formatInt(activeMerges.size)} collegamenti",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
            if (activeTab == 0 && entries.isNotEmpty()) {
                Button(
                    onClick = { vm.runMatcherNow() },
                    enabled = !state.matching,
                    colors = ButtonDefaults.buttonColors(containerColor = SolcoColors.AccentCyan),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    if (state.matching) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), color = Color(0xFF07070D), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, tint = Color(0xFF07070D), modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Auto-collega", color = Color(0xFF07070D), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
            }
        }

        // Top 2-tab switcher: Non collegati vs Già collegati
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = activeTab == 0,
                onClick = { activeTab = 0 },
                label = {
                    Text(
                        "Non collegati (${formatInt(entries.size)})",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = SolcoColors.AccentCyan.copy(alpha = 0.22f),
                    selectedLabelColor = SolcoColors.AccentCyan
                ),
                modifier = Modifier.weight(1f)
            )
            FilterChip(
                selected = activeTab == 1,
                onClick = { activeTab = 1 },
                label = {
                    Text(
                        "Già collegati",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = { Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(15.dp)) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = SolcoColors.AccentPink.copy(alpha = 0.22f),
                    selectedLabelColor = SolcoColors.AccentPink,
                    selectedLeadingIconColor = SolcoColors.AccentPink
                ),
                modifier = Modifier.weight(1f)
            )
        }

        if (activeTab == 0) {
            if (entries.isEmpty()) {
                EmptyPlaceholder(
                    icon = Icons.Rounded.CheckCircle,
                    title = "Tutto collegato!",
                    subtitle = "Nessun ascolto in attesa. Puoi comunque passare a \"Già collegati\" per unire due brani già in libreria."
                )
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 104.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(entries, key = { it.nameId }) { item ->
                        GlassCard(
                            onClick = {
                                selected = item
                                customQuery = "${item.artist} ${item.track}".trim()
                                searchResults = emptyList()
                                if (startsAsLocal(item)) {
                                    searchJob?.cancel()
                                    searching = false
                                } else {
                                    launchCandidateSearch(item.nameId, item.artist, item.track, item.album)
                                }
                            },
                            contentPadding = PaddingValues(12.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(item.track, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        "${item.artist}${if (item.album.isNotBlank()) " · ${item.album}" else ""}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text("${item.count} ascolti", style = MaterialTheme.typography.labelSmall, color = SolcoColors.AccentAmber)
                                }
                                Icon(Icons.Rounded.Link, contentDescription = "Collega", tint = SolcoColors.AccentCyan)
                            }
                        }
                    }
                }
            }
        } else {
            // Tab 1: Link already-linked tracks to other already-linked tracks + manage active links
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = linkedQuery,
                    onValueChange = { linkedQuery = it },
                    singleLine = true,
                    placeholder = { Text("Cerca un brano già collegato…") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    trailingIcon = {
                        if (linkedQuery.isNotEmpty()) {
                            IconButton(onClick = { linkedQuery = "" }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Pulisci")
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                )

                LazyColumn(
                    contentPadding = PaddingValues(top = 2.dp, bottom = 104.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (activeMerges.isNotEmpty()) {
                        item(key = "active_merges_header") {
                            GlassCard(
                                onClick = { showActiveMerges = !showActiveMerges },
                                glowBorder = true,
                                accentColor = SolcoColors.AccentPink,
                                contentPadding = PaddingValues(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            "Collegamenti manuali (${activeMerges.size})",
                                            fontWeight = FontWeight.Bold,
                                            color = SolcoColors.AccentPink
                                        )
                                        Text(
                                            if (showActiveMerges) "Tocca per nascondere" else "Tocca per vedere o scollegare",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = SolcoColors.TextSecondary
                                        )
                                    }
                                    Icon(Icons.Rounded.LinkOff, contentDescription = null, tint = SolcoColors.AccentPink)
                                }
                                if (showActiveMerges) {
                                    Spacer(Modifier.height(10.dp))
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        activeMerges.forEach { (pairIds, srcLabel, tgtLabel) ->
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(Color.White.copy(alpha = 0.04f))
                                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(srcLabel, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    Text("→ $tgtLabel", style = MaterialTheme.typography.labelSmall, color = SolcoColors.AccentCyan, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                }
                                                TextButton(
                                                    onClick = { vm.unlinkMergedTrack(pairIds.first, pairIds.second, srcLabel) },
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                                ) {
                                                    Text("Scollega", color = SolcoColors.AccentCoral, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (filteredLinkedSongs.isEmpty()) {
                        item(key = "linked_empty") {
                            EmptyPlaceholder(
                                icon = Icons.Rounded.Search,
                                title = "Nessun brano trovato",
                                subtitle = "Prova con un altro titolo, artista o album."
                            )
                        }
                    } else {
                        items(filteredLinkedSongs, key = { it.id }) { song ->
                            val plays = state.statsAll.song[song.id]?.plays ?: 0
                            val albumName = song.albums.firstOrNull()?.let { state.model.albums[it]?.name }.orEmpty()
                            val isLocalOnly = song.versions.any { it.startsWith("loc_tr:") } &&
                                song.versions.all { it.startsWith("loc_tr:") || it in state.model.absorbedTracks }
                            GlassCard(
                                onClick = { selectedLinkedSource = song },
                                contentPadding = PaddingValues(10.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    CoverArt(url = song.img, name = song.title, size = 44.dp)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(
                                                song.title,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            if (isLocalOnly) {
                                                Text(
                                                    "LOCALE",
                                                    fontSize = 9.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = SolcoColors.AccentMint,
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(6.dp))
                                                        .background(SolcoColors.AccentMint.copy(alpha = 0.16f))
                                                        .padding(horizontal = 5.dp, vertical = 1.dp)
                                                )
                                            }
                                        }
                                        Text(
                                            buildString {
                                                append(song.artists.joinToString(", ") { it.second }.ifBlank { "Artista sconosciuto" })
                                                if (albumName.isNotBlank()) append(" · $albumName")
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = SolcoColors.TextSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            "${formatInt(plays)} ascolti",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = SolcoColors.AccentCyan
                                        )
                                    }
                                    Icon(Icons.Rounded.Link, contentDescription = "Collega a un altro brano", tint = SolcoColors.AccentPink)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Bottom sheet for UNRESOLVED -> Existing library song / Online / Local
    selected?.let { entry ->
        // 0 = Libreria (brani già collegati), 1 = Online (Spotify/Deezer), 2 = Locale (File locale/Inedito)
        var mode by remember(entry.nameId) {
            mutableIntStateOf(if (startsAsLocal(entry)) 2 else 1)
        }
        val cleanInitialTitle = remember(entry.nameId) {
            Regex("\\.(mp3|flac|m4a|wav|ogg|opus|aac|wma)$", RegexOption.IGNORE_CASE)
                .replace(entry.track.trim(), "").trim()
        }
        val cleanInitialArtist = remember(entry.nameId) {
            val lower = entry.artist.trim().lowercase()
            if (lower in listOf("file locale", "<unknown>", "unknown", "unknown artist", "artista sconosciuto", "sconosciuto")) ""
            else entry.artist.trim()
        }

        ModalBottomSheet(
            onDismissRequest = {
                searchJob?.cancel()
                searching = false
                selected = null
            },
            containerColor = SolcoColors.BgSurface
        ) {
            Column(
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .imePadding()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Collega \"${entry.track}\"", style = MaterialTheme.typography.titleLarge)
                Text("${entry.artist} · ${entry.count} ascolti", style = MaterialTheme.typography.bodyMedium)

                // 3-way segmented mode selector: Library (already-linked) vs Online vs Local
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = mode == 0,
                        onClick = { mode = 0 },
                        label = { Text("Libreria", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) },
                        leadingIcon = { Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(15.dp)) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = SolcoColors.AccentPink.copy(alpha = 0.22f),
                            selectedLabelColor = SolcoColors.AccentPink,
                            selectedLeadingIconColor = SolcoColors.AccentPink
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = mode == 1,
                        onClick = {
                            mode = 1
                            if (searchResults.isEmpty() && !searching) {
                                launchCandidateSearch(entry.nameId, cleanInitialArtist, cleanInitialTitle, entry.album)
                            }
                        },
                        label = { Text("Online", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) },
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(15.dp)) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = SolcoColors.AccentCyan.copy(alpha = 0.22f),
                            selectedLabelColor = SolcoColors.AccentCyan,
                            selectedLeadingIconColor = SolcoColors.AccentCyan
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = mode == 2,
                        onClick = { mode = 2 },
                        label = { Text("Locale", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) },
                        leadingIcon = { Icon(Icons.Rounded.LibraryMusic, contentDescription = null, modifier = Modifier.size(15.dp)) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = SolcoColors.AccentMint.copy(alpha = 0.22f),
                            selectedLabelColor = SolcoColors.AccentMint,
                            selectedLeadingIconColor = SolcoColors.AccentMint
                        ),
                        modifier = Modifier.weight(1f)
                    )
                }

                when (mode) {
                    0 -> {
                        Text(
                            "Scegli un brano già collegato nella tua libreria: tutti gli ascolti passati e futuri andranno lì.",
                            style = MaterialTheme.typography.bodySmall,
                            color = SolcoColors.TextSecondary
                        )
                        ExistingSongPicker(
                            state = state,
                            hintTitle = cleanInitialTitle,
                            hintArtist = cleanInitialArtist,
                            onSelect = { targetSong ->
                                pendingUnresTarget = entry to targetSong
                            }
                        )
                    }

                    1 -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = customQuery,
                                onValueChange = { customQuery = it },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                                placeholder = { Text("Cerca su Spotify / Deezer…") }
                            )
                            IconButton(onClick = {
                                launchCandidateSearch(entry.nameId, "", customQuery, "")
                            }) {
                                Icon(Icons.Rounded.Search, contentDescription = "Cerca", tint = SolcoColors.AccentCyan)
                            }
                        }

                        if (searching) {
                            Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(color = SolcoColors.AccentCyan)
                            }
                        } else if (searchResults.isEmpty()) {
                            GlassCard(glowBorder = true, accentColor = SolcoColors.AccentMint, contentPadding = PaddingValues(14.dp)) {
                                Text(
                                    "Nessun risultato su Spotify / Deezer",
                                    fontWeight = FontWeight.Bold,
                                    color = SolcoColors.AccentMint
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "Puoi collegarlo subito a un brano già presente nella tua libreria, oppure salvarlo come nuovo file locale / inedito.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = SolcoColors.TextSecondary
                                )
                                Spacer(Modifier.height(10.dp))
                                OutlinedButton(
                                    onClick = { mode = 0 },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Rounded.Link, contentDescription = null, tint = SolcoColors.AccentPink, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Scegli tra i brani già collegati", color = SolcoColors.AccentPink, fontWeight = FontWeight.Bold)
                                }
                                Spacer(Modifier.height(6.dp))
                                Button(
                                    onClick = { mode = 2 },
                                    colors = ButtonDefaults.buttonColors(containerColor = SolcoColors.AccentMint),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Rounded.LibraryMusic, contentDescription = null, tint = Color(0xFF07070D), modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Salva come file locale / inedito", color = Color(0xFF07070D), fontWeight = FontWeight.Bold)
                                }
                            }
                        } else {
                            LazyColumn(modifier = Modifier.height(260.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(searchResults, key = { it.trackId }) { cand ->
                                    GlassCard(
                                        onClick = {
                                            searchJob?.cancel()
                                            vm.linkUnresolved(entry.nameId, cand)
                                            selected = null
                                        },
                                        contentPadding = PaddingValues(10.dp)
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            CoverArt(url = cand.albumImg, name = cand.title, size = 44.dp)
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(cand.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text(
                                                    "${cand.trackArtists.joinToString(", ") { it.second }} · ${cand.albumName.orEmpty()}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Text(
                                                if (cand.source == "sp") "Spotify" else "Deezer",
                                                fontSize = 11.sp,
                                                color = if (cand.source == "sp") SolcoColors.AccentMint else SolcoColors.AccentViolet,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    else -> {
                        LocalTrackEditorForm(
                            state = state,
                            initialTitle = cleanInitialTitle,
                            initialArtists = cleanInitialArtist,
                            initialAlbum = entry.album,
                            initialDurationMs = 180_000L,
                            confirmLabel = "Salva e collega agli artisti",
                            onConfirm = { title, artists, album, durMs ->
                                searchJob?.cancel()
                                vm.linkUnresolvedAsLocal(entry.nameId, title, artists, album, durMs)
                                selected = null
                            }
                        )
                    }
                }

                TextButton(
                    onClick = {
                        searchJob?.cancel()
                        vm.ignoreUnresolved(entry.nameId)
                        selected = null
                    },
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text("Ignora questo brano", color = SolcoColors.AccentCoral)
                }
                Spacer(Modifier.height(14.dp))
            }
        }
    }

    // Confirmation dialog for UNRESOLVED -> Existing library song
    pendingUnresTarget?.let { (entry, targetSong) ->
        val tgtPlays = state.statsAll.song[targetSong.id]?.plays ?: 0
        val tgtArtists = targetSong.artists.joinToString(", ") { it.second }.ifBlank { "Artista sconosciuto" }
        AlertDialog(
            onDismissRequest = { pendingUnresTarget = null },
            title = { Text("Collegare al brano?") },
            text = {
                Text(
                    "\"${entry.track}\" (${formatInt(entry.count)} ascolti) verrà collegato a \"${targetSong.title}\" — $tgtArtists (${formatInt(tgtPlays)} ascolti)."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    searchJob?.cancel()
                    vm.linkUnresolvedToExisting(entry.nameId, targetSong.id, targetSong.title)
                    pendingUnresTarget = null
                    selected = null
                }) {
                    Text("Collega", color = SolcoColors.AccentMint, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingUnresTarget = null }) { Text("Annulla") }
            }
        )
    }

    // Bottom sheet for ALREADY-LINKED -> ALREADY-LINKED song merge
    selectedLinkedSource?.let { sourceSong ->
        val srcPlays = state.statsAll.song[sourceSong.id]?.plays ?: 0
        ModalBottomSheet(
            onDismissRequest = { selectedLinkedSource = null },
            containerColor = SolcoColors.BgSurface
        ) {
            Column(
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .imePadding(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Collega \"${sourceSong.title}\"", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Scegli il brano già collegato in cui unire i suoi ${formatInt(srcPlays)} ascolti.",
                    style = MaterialTheme.typography.bodySmall,
                    color = SolcoColors.TextSecondary
                )
                ExistingSongPicker(
                    state = state,
                    excludeSongIds = setOf(sourceSong.id),
                    hintTitle = sourceSong.title,
                    hintArtist = sourceSong.artists.firstOrNull()?.second.orEmpty(),
                    onSelect = { targetSong ->
                        pendingSongMerge = sourceSong to targetSong
                    }
                )
                Spacer(Modifier.height(14.dp))
            }
        }
    }

    // Confirmation dialog for ALREADY-LINKED -> ALREADY-LINKED song merge
    pendingSongMerge?.let { (sourceSong, targetSong) ->
        val srcPlays = state.statsAll.song[sourceSong.id]?.plays ?: 0
        val tgtPlays = state.statsAll.song[targetSong.id]?.plays ?: 0
        val tgtArtists = targetSong.artists.joinToString(", ") { it.second }.ifBlank { "Artista sconosciuto" }
        AlertDialog(
            onDismissRequest = { pendingSongMerge = null },
            title = { Text("Unire questi due brani?") },
            text = {
                Text(
                    "Tutti gli ascolti di \"${sourceSong.title}\" (${formatInt(srcPlays)} ascolti) verranno uniti a \"${targetSong.title}\" — $tgtArtists (${formatInt(tgtPlays)} ascolti).\n\nPotrai scollegarli in qualsiasi momento."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.linkExistingSongToSong(sourceSong.id, sourceSong.title, targetSong.id, targetSong.title)
                    pendingSongMerge = null
                    selectedLinkedSource = null
                }) {
                    Text("Collega", color = SolcoColors.AccentPink, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingSongMerge = null }) { Text("Annulla") }
            }
        )
    }
}

@Composable
internal fun ExistingSongPicker(
    state: SolcoUiSnapshot,
    excludeSongIds: Set<String> = emptySet(),
    hintTitle: String = "",
    hintArtist: String = "",
    emptyHint: String = "Nessun brano trovato nella tua libreria",
    onSelect: (ResolvedSong) -> Unit
) {
    var query by remember(hintTitle, hintArtist, excludeSongIds) { mutableStateOf("") }

    val candidates = remember(state.model.songs, state.model.albums, state.statsAll.song, excludeSongIds, hintTitle, hintArtist, query) {
        val normQ = TextNormalizer.norm(query)
        val qTokens = normQ.split(" ").filter { it.isNotBlank() }
        val cleanHintTitle = TextNormalizer.cleanTrackTitle(hintTitle)
        val hintTitleTokens = cleanHintTitle.split(" ").filter { it.length >= 2 }
        val hintArtistNorm = TextNormalizer.norm(hintArtist)

        state.model.songs.values
            .asSequence()
            .filter { it.id !in excludeSongIds && it.title.isNotBlank() && it.title != "?" && it.title != "…" }
            .mapNotNull { song ->
                val normTitle = TextNormalizer.norm(song.title)
                val cleanTitle = TextNormalizer.cleanTrackTitle(song.title)
                val normArtists = song.artists.joinToString(" ") { TextNormalizer.norm(it.second) }
                val normAlbums = song.albums.mapNotNull { state.model.albums[it]?.name }.joinToString(" ") { TextNormalizer.norm(it) }

                if (qTokens.isNotEmpty()) {
                    val hay = "$normTitle $normArtists $normAlbums"
                    if (!qTokens.all { it in hay }) return@mapNotNull null
                }

                var score = 0
                if (normQ.isNotEmpty()) {
                    if (normTitle == normQ || cleanTitle == normQ) score += 1000
                    else if (normTitle.startsWith(normQ)) score += 600
                    else if (normQ in normTitle) score += 300
                } else {
                    if (cleanHintTitle.isNotEmpty()) {
                        if (cleanTitle == cleanHintTitle) score += 1000
                        else if (cleanHintTitle in cleanTitle || cleanTitle in cleanHintTitle) score += 450
                        else {
                            val shared = hintTitleTokens.count { it in cleanTitle }
                            score += shared * 120
                        }
                    }
                    if (hintArtistNorm.isNotEmpty() && hintArtistNorm in normArtists) {
                        score += 220
                    }
                }
                song to score
            }
            .sortedWith(
                compareByDescending<Pair<ResolvedSong, Int>> { it.second }
                    .thenByDescending { state.statsAll.song[it.first.id]?.plays ?: 0 }
                    .thenBy { it.first.title.lowercase() }
            )
            .take(60)
            .map { it.first }
            .toList()
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            placeholder = { Text("Cerca per titolo, artista o album…") },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) {
                        Icon(Icons.Rounded.Close, contentDescription = "Pulisci")
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        )

        if (candidates.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxWidth().height(110.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(emptyHint, style = MaterialTheme.typography.bodySmall, color = SolcoColors.TextSecondary, textAlign = TextAlign.Center)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().height(280.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(candidates, key = { it.id }) { song ->
                    val plays = state.statsAll.song[song.id]?.plays ?: 0
                    val albumName = song.albums.firstOrNull()?.let { state.model.albums[it]?.name }.orEmpty()
                    val isLocalOnly = song.versions.any { it.startsWith("loc_tr:") } &&
                        song.versions.all { it.startsWith("loc_tr:") || it in state.model.absorbedTracks }
                    GlassCard(
                        onClick = { onSelect(song) },
                        contentPadding = PaddingValues(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CoverArt(url = song.img, name = song.title, size = 42.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        song.title,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (isLocalOnly) {
                                        Text(
                                            "LOCALE",
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = SolcoColors.AccentMint,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(SolcoColors.AccentMint.copy(alpha = 0.16f))
                                                .padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                                Text(
                                    buildString {
                                        append(song.artists.joinToString(", ") { it.second }.ifBlank { "Artista sconosciuto" })
                                        if (albumName.isNotBlank()) append(" · $albumName")
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = SolcoColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                "${formatInt(plays)}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = SolcoColors.AccentCyan
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun parseDurationMmSs(raw: String, fallbackMs: Long = 180_000L): Long {
    val s = raw.trim()
    if (s.isBlank()) return fallbackMs
    return if (s.contains(":")) {
        val parts = s.split(":")
        val totalSec = when (parts.size) {
            3 -> {
                val h = parts[0].trim().toLongOrNull() ?: return fallbackMs
                val m = parts[1].trim().toLongOrNull() ?: return fallbackMs
                val sec = parts[2].trim().toLongOrNull() ?: 0L
                h * 3600L + m * 60L + sec
            }
            else -> {
                val m = parts.getOrNull(0)?.trim()?.toLongOrNull() ?: return fallbackMs
                val sec = parts.getOrNull(1)?.trim()?.toLongOrNull() ?: 0L
                m * 60L + sec
            }
        }
        (totalSec * 1000L).coerceIn(30_000L, 180L * 60_000L)
    } else {
        val v = s.toLongOrNull() ?: return fallbackMs
        // Values <= 15 treated as minutes, otherwise seconds
        val sec = if (v <= 15L) v * 60L else v
        (sec * 1000L).coerceIn(30_000L, 180L * 60_000L)
    }
}

internal fun formatDurationMmSs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(30L)
    val m = totalSec / 60L
    val s = totalSec % 60L
    return "%d:%02d".format(m, s)
}

@Composable
internal fun LocalTrackEditorForm(
    state: SolcoUiSnapshot,
    initialTitle: String,
    initialArtists: String,
    initialAlbum: String,
    initialDurationMs: Long,
    confirmLabel: String,
    onConfirm: (title: String, artists: String, album: String, durationMs: Long) -> Unit
) {
    var title by remember(initialTitle) { mutableStateOf(initialTitle) }
    var artists by remember(initialArtists) { mutableStateOf(initialArtists) }
    var album by remember(initialAlbum) { mutableStateOf(initialAlbum) }
    var durationStr by remember(initialDurationMs) { mutableStateOf(formatDurationMmSs(initialDurationMs)) }

    // Ranked canonical artists from user's real library for 1-tap autocomplete (prevents typos & guarantees exact linking!)
    val rankedArtists = remember(state.model.artists, state.statsAll.artist) {
        state.model.artists.values
            .filter { it.name.isNotBlank() && it.name != "?" && it.name != "…" }
            .sortedByDescending { state.statsAll.artist[it.id]?.plays ?: 0 }
    }

    val currentToken = remember(artists) {
        artists.substringAfterLast(",").trim()
    }
    val alreadyEnteredNorms = remember(artists) {
        val beforeLast = if (artists.contains(",")) artists.substringBeforeLast(",") else ""
        TextNormalizer.splitArtistString(beforeLast).map { TextNormalizer.norm(it) }.toSet()
    }
    val artistSuggestions = remember(currentToken, rankedArtists, alreadyEnteredNorms) {
        val q = TextNormalizer.norm(currentToken)
        rankedArtists.filter { a ->
            val an = TextNormalizer.norm(a.name)
            an !in alreadyEnteredNorms && (q.isEmpty() || an.contains(q))
        }.take(8)
    }

    // Suggest existing albums of the primary typed artist
    val primaryArtistId = remember(artists, rankedArtists) {
        val first = TextNormalizer.splitArtistString(artists).firstOrNull().orEmpty()
        val fn = TextNormalizer.norm(first)
        if (fn.isEmpty()) null else rankedArtists.firstOrNull { TextNormalizer.norm(it.name) == fn }?.id
    }
    val albumSuggestions = remember(primaryArtistId, album, state.model.albums) {
        if (primaryArtistId == null) emptyList()
        else {
            val q = TextNormalizer.norm(album)
            state.model.albums.values
                .filter { al ->
                    al.aliasOf == null &&
                        al.artists.any { it.first == primaryArtistId } &&
                        (q.isEmpty() || TextNormalizer.norm(al.name).contains(q))
                }
                .distinctBy { TextNormalizer.cleanAlbumTitle(it.name) }
                .take(6)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "Collega questo file locale direttamente ai tuoi artisti reali (anche più artisti/feat separati da virgola). Lo fai una volta sola: i prossimi ascolti da Melo verranno contati in automatico!",
            style = MaterialTheme.typography.bodySmall,
            color = SolcoColors.TextSecondary
        )

        OutlinedTextField(
            value = title,
            onValueChange = { title = it },
            label = { Text("Titolo brano") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = artists,
            onValueChange = { artists = it },
            label = { Text("Artisti (+ tutti i feat separati da virgola)") },
            placeholder = { Text("Es. MACE, Noyz Narcos, IBRAH") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        if (artistSuggestions.isNotEmpty()) {
            Text(
                if (currentToken.isBlank()) "Tocca i tuoi artisti per aggiungerli (anche feat):" else "Artisti nella tua libreria:",
                style = MaterialTheme.typography.labelSmall,
                color = SolcoColors.AccentCyan
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                artistSuggestions.forEach { art ->
                    FilterChip(
                        selected = false,
                        onClick = {
                            val prefix = if (artists.contains(",")) {
                                artists.substringBeforeLast(",").trim().let { if (it.isNotEmpty()) "$it, " else "" }
                            } else ""
                            artists = "$prefix${art.name}, "
                        },
                        label = { Text(art.name, fontSize = 12.sp) },
                        leadingIcon = {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(14.dp), tint = SolcoColors.AccentMint)
                        }
                    )
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = album,
                onValueChange = { album = it },
                label = { Text("Album (opzionale)") },
                placeholder = { Text("Vuoto = Singolo") },
                singleLine = true,
                modifier = Modifier.weight(1.6f)
            )
            OutlinedTextField(
                value = durationStr,
                onValueChange = { durationStr = it },
                label = { Text("Durata") },
                placeholder = { Text("3:00") },
                singleLine = true,
                modifier = Modifier.weight(0.9f)
            )
        }

        if (albumSuggestions.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                albumSuggestions.forEach { al ->
                    FilterChip(
                        selected = TextNormalizer.norm(album) == TextNormalizer.norm(al.name),
                        onClick = { album = al.name },
                        label = { Text(al.name, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }
            }
        }

        val canSave = title.isNotBlank() && TextNormalizer.splitArtistString(artists).isNotEmpty()
        Button(
            onClick = {
                onConfirm(
                    title.trim(),
                    artists.trim().trimEnd(',').trim(),
                    album.trim(),
                    parseDurationMmSs(durationStr, initialDurationMs)
                )
            },
            enabled = canSave,
            colors = ButtonDefaults.buttonColors(containerColor = SolcoColors.AccentMint),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Rounded.Check, contentDescription = null, tint = Color(0xFF07070D), modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(confirmLabel, color = Color(0xFF07070D), fontWeight = FontWeight.Bold)
        }
    }
}

// ==================== IMPORT SPOTIFY HISTORY SCREEN ====================

@Composable
fun ImportScreen(
    state: SolcoUiSnapshot,
    vm: SolcoViewModel,
    onBack: () -> Unit
) {
    var busy by remember { mutableStateOf(false) }
    var summary by remember { mutableStateOf<ImportSummary?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            busy = true; error = null; summary = null
            vm.importSpotifyHistory(uris) { sum, err ->
                summary = sum; error = err; busy = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Indietro") }
            Text("Importa storico Spotify", style = MaterialTheme.typography.headlineMedium)
        }

        GlassCard(glowBorder = true, accentColor = SolcoColors.AccentMint) {
            Text("Carica i file di Spotify Privacy", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                "Supporta sia i file ZIP sia i singoli JSON (Streaming_History_Audio_*.json o StreamingHistory_music_*.json). Gli ascolti già presenti vengono deduplicati automaticamente.",
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(Modifier.height(14.dp))
            Button(
                onClick = { picker.launch(arrayOf("application/zip", "application/json", "*/*")) },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = SolcoColors.AccentMint)
            ) {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), color = Color(0xFF07070D), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Rounded.UploadFile, contentDescription = null, tint = Color(0xFF07070D))
                    Spacer(Modifier.width(8.dp))
                    Text("Scegli file ZIP o JSON", color = Color(0xFF07070D), fontWeight = FontWeight.ExtraBold)
                }
            }
        }

        Text("Ascolti Spotify già salvati: ${formatInt(state.model.spCount)}", style = MaterialTheme.typography.bodyMedium, color = SolcoColors.AccentCyan)

        summary?.let { s ->
            GlassCard(accentColor = SolcoColors.AccentCyan, glowBorder = true) {
                Text("Importazione completata!", style = MaterialTheme.typography.titleMedium, color = SolcoColors.AccentMint)
                Text("File letti: ${s.filesParsed} · Ascolti importati: ${formatInt(s.keptPlays)}")
                Text("Scartati (<30s): ${formatInt(s.skippedShort)} · Podcast: ${formatInt(s.skippedPodcasts)}", style = MaterialTheme.typography.labelSmall)
            }
        }
        error?.let {
            Text(it, color = SolcoColors.AccentCoral)
        }
    }
}

// ==================== SETTINGS SCREEN ====================

@Composable
fun SettingsScreen(
    state: SolcoUiSnapshot,
    vm: SolcoViewModel,
    onBack: () -> Unit
) {
    val lb = state.listenBrainzConfig
    val lbProfile = state.listenBrainzProfile
    val lbStatus = state.listenBrainzStatus
    val lfm = state.lastFmConfig
    val sp = state.spotifyConfig
    val goals = state.goalsConfig

    var lbUser by remember(lb.user) { mutableStateOf(lb.user) }
    var lbToken by remember(lb.token) { mutableStateOf(lb.token) }
    var lbBusy by remember { mutableStateOf(false) }
    var lbErr by remember { mutableStateOf<String?>(null) }

    var lfmUser by remember(lfm.user) { mutableStateOf(lfm.user) }
    var lfmKey by remember(lfm.key) { mutableStateOf(lfm.key) }
    var lfmBusy by remember { mutableStateOf(false) }
    var lfmErr by remember { mutableStateOf<String?>(null) }

    var spId by remember(sp.id) { mutableStateOf(sp.id) }
    var spSecret by remember(sp.secret) { mutableStateOf(sp.secret) }
    var spBusy by remember { mutableStateOf(false) }
    var spErr by remember { mutableStateOf<String?>(null) }

    var albumStart by remember(goals.album.start) { mutableStateOf(goals.album.start.ifBlank { LocalDate.now().toString() }) }
    var albumPer by remember(goals.album.per) { mutableStateOf(goals.album.per.toString()) }
    var trackStart by remember(goals.track.start) { mutableStateOf(goals.track.start.ifBlank { LocalDate.now().toString() }) }
    var trackPer by remember(goals.track.per) { mutableStateOf(goals.track.per.toString()) }
    var goalsErr by remember { mutableStateOf<String?>(null) }
    var confirmLogout by remember { mutableStateOf(false) }
    val paused = goals.pauses.any { it.to == null }

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val isServiceConnected by LocalScrobbleBus.isConnected.collectAsState()
    val isForegroundProtected by LocalScrobbleBus.isForegroundProtected.collectAsState()
    var hasNotifPerm by remember { mutableStateOf(ScrobblerPrefs.hasNotificationListenerPermission(context)) }
    var hasPostNotifPerm by remember { mutableStateOf(ScrobblerPrefs.hasPostNotificationsPermission(context)) }
    var ignoringBattery by remember { mutableStateOf(ScrobblerPrefs.isIgnoringBatteryOptimizations(context)) }
    var directEnabled by remember { mutableStateOf(ScrobblerPrefs.isEnabled(context)) }
    var keepAliveNotif by remember { mutableStateOf(ScrobblerPrefs.isKeepAliveNotificationEnabled(context)) }
    var detectedApps by remember { mutableStateOf(ScrobblerPrefs.getDetectedApps(context)) }
    var todayDirectCount by remember { mutableIntStateOf(ScrobblerPrefs.getTodayCount(context)) }
    var lastDirectInfo by remember { mutableStateOf(ScrobblerPrefs.getLastScrobbleInfo(context)) }

    fun openAppNotifSettings() {
        runCatching {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            }
            context.startActivity(intent)
        }.onFailure {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                )
            }
        }
    }

    val postNotifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasPostNotifPerm = granted || ScrobblerPrefs.hasPostNotificationsPermission(context)
        if (hasPostNotifPerm) {
            keepAliveNotif = true
            ScrobblerPrefs.setKeepAliveNotificationEnabled(context, true)
            SolcoMediaListenerService.refreshNotification(context)
            vm.showToast("Notifica live silenziosa attivata!")
        } else {
            vm.showToast("Abilita le notifiche di Solco nelle impostazioni di sistema")
            openAppNotifSettings()
        }
    }

    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, ev ->
            if (ev == Lifecycle.Event.ON_RESUME) {
                hasNotifPerm = ScrobblerPrefs.hasNotificationListenerPermission(context)
                hasPostNotifPerm = ScrobblerPrefs.hasPostNotificationsPermission(context)
                ignoringBattery = ScrobblerPrefs.isIgnoringBatteryOptimizations(context)
                directEnabled = ScrobblerPrefs.isEnabled(context)
                keepAliveNotif = ScrobblerPrefs.isKeepAliveNotificationEnabled(context)
                detectedApps = ScrobblerPrefs.getDetectedApps(context)
                todayDirectCount = ScrobblerPrefs.getTodayCount(context)
                lastDirectInfo = ScrobblerPrefs.getLastScrobbleInfo(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Indietro") }
                Text("Impostazioni", style = MaterialTheme.typography.headlineMedium)
            }
        }

        // ListenBrainz (100% Free, Native Offline-Queue Sync with Melo!)
        item {
            val lbConnected = lb.user.isNotBlank()
            GlassCard(
                glowBorder = true,
                accentColor = if (lbConnected) SolcoColors.AccentMint else SolcoColors.AccentCyan
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("ListenBrainz (Consigliato · Melo)", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = when {
                                lbConnected -> "CONNESSO · ${lb.user}" + (lbProfile?.let { " (${formatInt(it.playcount.toInt())} ascolti)" } ?: "")
                                else -> "100% GRATIS · NESSUN SKIP · CODA OFFLINE"
                            },
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = if (lbConnected) SolcoColors.AccentMint else SolcoColors.AccentCyan
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Collega ListenBrainz su Melo (con il tuo User Token da listenbrainz.org/settings) e inserisci qui sotto il tuo username: Solco sincronizzerà ogni ascolto e \"In ascolto ora\" gratis, senza skip e senza dipendere dal background Android.",
                    style = MaterialTheme.typography.bodyMedium
                )
                lbStatus?.error?.let { errTxt ->
                    if (!lbStatus.ok) {
                        Spacer(Modifier.height(4.dp))
                        Text("Ultimo sync: $errTxt", color = SolcoColors.AccentAmber, fontSize = 11.sp)
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = lbUser,
                    onValueChange = { lbUser = it },
                    label = { Text("Username ListenBrainz") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = lbToken,
                    onValueChange = { lbToken = it },
                    label = { Text("User Token (facoltativo)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                lbErr?.let { Text(it, color = SolcoColors.AccentCoral, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)) }
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = {
                        if (lbUser.isBlank()) {
                            lbErr = "Inserisci il tuo username ListenBrainz"
                            return@Button
                        }
                        lbBusy = true; lbErr = null
                        vm.saveListenBrainz(lbUser.trim(), lbToken.trim()) { err -> lbErr = err; lbBusy = false }
                    },
                    enabled = !lbBusy,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = SolcoColors.AccentCyan)
                ) {
                    Text(
                        if (lbBusy) "Verifica…" else "Salva & Sincronizza ListenBrainz",
                        color = Color(0xFF06060B),
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                if (lbConnected) {
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = {
                            lbUser = ""; lbToken = ""; lbErr = null
                            vm.disconnectListenBrainz()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Scollega ListenBrainz", color = SolcoColors.TextSecondary, fontSize = 12.sp)
                    }
                }
            }
        }

        // Direct Android MediaSession Scrobbler (Spotishit / Spotify / YouTube Music / any player!)
        item {
            val active = hasNotifPerm && directEnabled && isServiceConnected
            val statusColor = when {
                active -> SolcoColors.AccentMint
                hasNotifPerm && directEnabled && !isServiceConnected -> SolcoColors.AccentCoral
                else -> SolcoColors.AccentAmber
            }
            GlassCard(
                glowBorder = true,
                accentColor = statusColor
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            Icons.Rounded.Equalizer,
                            contentDescription = null,
                            tint = statusColor
                        )
                        Column {
                            Text("Tracciamento diretto", style = MaterialTheme.typography.titleLarge)
                            Text(
                                text = when {
                                    !hasNotifPerm -> "PERMESSO NECESSARIO"
                                    !directEnabled -> "DISATTIVATO"
                                    isServiceConnected && isForegroundProtected -> "PROTETTO E ATTIVO · Oggi: $todayDirectCount ascolti"
                                    isServiceConnected -> "CONNESSO E ATTIVO · Oggi: $todayDirectCount ascolti"
                                    else -> "SCOLLEGATO DA ANDROID — tocca Ricollega"
                                },
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = statusColor
                            )
                        }
                    }
                    if (hasNotifPerm) {
                        Switch(
                            checked = directEnabled,
                            onCheckedChange = {
                                directEnabled = it
                                ScrobblerPrefs.setEnabled(context, it)
                                SolcoMediaListenerService.refreshNotification(context)
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = SolcoColors.AccentMint
                            )
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Rileva automaticamente ciò che ascolti sul telefono da Spotishit, Spotify o qualsiasi app musicale anche a schermo spento.",
                    style = MaterialTheme.typography.bodyMedium
                )
                lastDirectInfo.first?.let { lastTxt ->
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Ultimo registrato: $lastTxt",
                        style = MaterialTheme.typography.labelSmall,
                        color = SolcoColors.AccentCyan,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(10.dp))
                if (!hasNotifPerm) {
                    Button(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = SolcoColors.AccentMint)
                    ) {
                        Text(
                            "Attiva \"Accesso alle notifiche\" per Solco",
                            color = Color(0xFF06060B),
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                } else {
                    if (!isServiceConnected) {
                        Button(
                            onClick = {
                                SolcoMediaListenerService.requestRebindIfNeeded(context, forceToggle = true)
                                vm.showToast("Ricollegamento servizio richiesto! Se resta scollegato, disattiva e riattiva Solco nelle notifiche.")
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = SolcoColors.AccentCoral)
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Ricollega servizio ora", color = Color.White, fontWeight = FontWeight.ExtraBold)
                        }
                        Spacer(Modifier.height(6.dp))
                    }

                    // Silent live status notification & Foreground Service protection
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(SolcoColors.CardElevated)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                "Notifica live silenziosa (Sempre attivo)",
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                color = SolcoColors.TextPrimary
                            )
                            Text(
                                "Mostra \"✅ Registrato\" per ogni brano nella tendina e impedisce ad Android di chiudere Solco.",
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                        Switch(
                            checked = keepAliveNotif && hasPostNotifPerm,
                            onCheckedChange = { on ->
                                if (on && !hasPostNotifPerm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    postNotifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    keepAliveNotif = on
                                    ScrobblerPrefs.setKeepAliveNotificationEnabled(context, on)
                                    SolcoMediaListenerService.refreshNotification(context)
                                }
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = SolcoColors.AccentCyan
                            )
                        )
                    }
                    if (!hasPostNotifPerm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        Spacer(Modifier.height(6.dp))
                        OutlinedButton(
                            onClick = { postNotifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "Consenti notifica silenziosa \"✅ Registrato\"",
                                color = SolcoColors.AccentCyan,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))

                    if (!ignoringBattery) {
                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(
                                        Intent(
                                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                            Uri.parse("package:${context.packageName}")
                                        )
                                    )
                                }.onFailure {
                                    runCatching {
                                        context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "Disattiva risparmio batteria per Solco (consigliato!)",
                                color = SolcoColors.AccentAmber,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                    } else {
                        Text(
                            "✓ Batteria senza restrizioni (non viene chiuso in background)",
                            style = MaterialTheme.typography.labelSmall,
                            color = SolcoColors.AccentMint
                        )
                        Spacer(Modifier.height(8.dp))
                    }

                    if (detectedApps.isNotEmpty()) {
                        Text(
                            "App musicali rilevate sul telefono:",
                            style = MaterialTheme.typography.labelMedium,
                            color = SolcoColors.AccentCyan
                        )
                        Spacer(Modifier.height(6.dp))
                        detectedApps.forEach { app ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(app.label, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(app.packageName, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Switch(
                                    checked = app.enabled,
                                    onCheckedChange = { on ->
                                        ScrobblerPrefs.setPackageAllowed(context, app.packageName, on)
                                        detectedApps = ScrobblerPrefs.getDetectedApps(context)
                                    },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = Color.White,
                                        checkedTrackColor = SolcoColors.AccentViolet
                                    )
                                )
                            }
                        }
                    } else {
                        Text(
                            "Premi play su Spotishit o sul tuo player: l'app apparirà qui subito e gli ascolti (>30s) verranno registrati in automatico!",
                            style = MaterialTheme.typography.labelSmall,
                            color = SolcoColors.AccentCyan
                        )
                    }
                }
            }
        }

        // Last.fm
        item {
            GlassCard(glowBorder = lfm.user.isNotBlank(), accentColor = SolcoColors.AccentCoral) {
                Text("Last.fm", style = MaterialTheme.typography.titleLarge)
                Text("Sincronizza automaticamente gli ascolti in tempo reale.", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(value = lfmUser, onValueChange = { lfmUser = it }, label = { Text("Username Last.fm") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = lfmKey, onValueChange = { lfmKey = it }, label = { Text("API Key Last.fm") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                lfmErr?.let { Text(it, color = SolcoColors.AccentCoral, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)) }
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = {
                        if (lfmUser.isBlank() || lfmKey.isBlank()) {
                            lfmErr = "Inserisci sia username sia API Key Last.fm"
                            return@Button
                        }
                        lfmBusy = true; lfmErr = null
                        vm.saveLastFm(lfmUser.trim(), lfmKey.trim()) { err -> lfmErr = err; lfmBusy = false }
                    },
                    enabled = !lfmBusy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (lfmBusy) "Verifica…" else "Salva & Sincronizza Last.fm", fontWeight = FontWeight.Bold)
                }
                if (lfm.user.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = {
                            lfmUser = ""; lfmKey = ""; lfmErr = null
                            vm.disconnectLastFm()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Scollega Last.fm (usa solo Tracciamento diretto)", color = SolcoColors.TextSecondary, fontSize = 12.sp)
                    }
                }
            }
        }

        // Spotify API
        item {
            GlassCard(glowBorder = sp.id.isNotBlank(), accentColor = SolcoColors.AccentMint) {
                Text("Spotify API", style = MaterialTheme.typography.titleLarge)
                Text("Migliora il riconoscimento dei brani e la scansione delle nuove uscite (inclusi i featuring). Se vuoto, Solco usa comunque Deezer.", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(value = spId, onValueChange = { spId = it }, label = { Text("Client ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = spSecret, onValueChange = { spSecret = it }, label = { Text("Client Secret") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                spErr?.let { Text(it, color = SolcoColors.AccentCoral, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)) }
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = {
                        if (spId.isBlank() || spSecret.isBlank()) {
                            spErr = "Inserisci sia Client ID sia Client Secret"
                            return@Button
                        }
                        spBusy = true; spErr = null
                        vm.saveSpotify(spId.trim(), spSecret.trim()) { err -> spErr = err; spBusy = false }
                    },
                    enabled = !spBusy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (spBusy) "Verifica…" else "Salva credenziali Spotify", fontWeight = FontWeight.Bold)
                }
            }
        }

        // Goals
        item {
            GlassCard {
                Text("Obiettivi giornalieri", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = albumStart,
                        onValueChange = { albumStart = it; goalsErr = null },
                        label = { Text("Inizio album (AAAA-MM-GG)") },
                        singleLine = true,
                        modifier = Modifier.weight(1.4f)
                    )
                    OutlinedTextField(
                        value = albumPer,
                        onValueChange = { albumPer = it.filter(Char::isDigit); goalsErr = null },
                        label = { Text("Album/g") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(0.8f)
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = trackStart,
                        onValueChange = { trackStart = it; goalsErr = null },
                        label = { Text("Inizio singoli (AAAA-MM-GG)") },
                        singleLine = true,
                        modifier = Modifier.weight(1.4f)
                    )
                    OutlinedTextField(
                        value = trackPer,
                        onValueChange = { trackPer = it.filter(Char::isDigit); goalsErr = null },
                        label = { Text("Singoli/g") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(0.8f)
                    )
                }
                goalsErr?.let { Text(it, color = SolcoColors.AccentCoral, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)) }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val aDate = runCatching { LocalDate.parse(albumStart.trim()).toString() }.getOrNull()
                            val tDate = runCatching { LocalDate.parse(trackStart.trim()).toString() }.getOrNull()
                            if (aDate == null || tDate == null) {
                                goalsErr = "Usa il formato data AAAA-MM-GG (es. ${LocalDate.now()})"
                                return@Button
                            }
                            goalsErr = null
                            vm.saveGoals(
                                goals.copy(
                                    album = GoalRule(aDate, albumPer.toIntOrNull()?.coerceIn(1, 50) ?: 1),
                                    track = GoalRule(tDate, trackPer.toIntOrNull()?.coerceIn(1, 50) ?: 1)
                                )
                            )
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Salva")
                    }
                    OutlinedButton(onClick = { vm.toggleGoalsPause() }) {
                        Icon(if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (paused) "Riprendi" else "Pausa")
                    }
                }
            }
        }

        // Catalog maintenance: refresh outdated artist profile images & fix '?' stub tracks
        item {
            GlassCard(glowBorder = true, accentColor = SolcoColors.AccentCyan) {
                Text("Manutenzione catalogo", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Aggiorna le foto profilo vecchie degli artisti e scarica i nomi mancanti di eventuali brani senza titolo.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = { vm.refreshArtistImagesNow() },
                    enabled = !state.refreshingPhotos,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = SolcoColors.AccentCyan)
                ) {
                    if (state.refreshingPhotos) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), color = Color(0xFF07070D), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Aggiorno foto (${state.photoProgress})…", color = Color(0xFF07070D), fontWeight = FontWeight.Bold)
                    } else {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = Color(0xFF07070D), modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Aggiorna tutte le foto profilo artisti", color = Color(0xFF07070D), fontWeight = FontWeight.ExtraBold)
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { vm.resolveUnknownTracksNow() },
                    enabled = !state.matching,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (state.matching) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), color = SolcoColors.AccentViolet, strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(state.matchProgress.ifBlank { "Riparazione in corso…" }, color = SolcoColors.AccentViolet)
                    } else {
                        Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, tint = SolcoColors.AccentViolet, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Ripara brani e artisti senza nome", color = SolcoColors.AccentViolet)
                    }
                }
            }
        }

        // Account
        item {
            GlassCard {
                Text("Account sincronizzato", style = MaterialTheme.typography.titleMedium)
                Text(state.userEmail.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = SolcoColors.AccentCyan)
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { confirmLogout = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.AutoMirrored.Rounded.Logout, contentDescription = null, tint = SolcoColors.AccentCoral, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Esci dall'account", color = SolcoColors.AccentCoral)
                }
            }
        }
    }

    if (confirmLogout) {
        AlertDialog(
            onDismissRequest = { confirmLogout = false },
            title = { Text("Uscire dall'account?") },
            text = { Text("Verrai disconnesso da ${state.userEmail.orEmpty()} e la cache locale su questo telefono verrà pulita.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmLogout = false
                    vm.signOut()
                }) { Text("Esci", color = SolcoColors.AccentCoral, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { confirmLogout = false }) { Text("Annulla") }
            }
        )
    }
}
