package app.solco.music.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.solco.music.data.model.GoalsConfig
import app.solco.music.data.model.PeriodStats
import app.solco.music.data.model.ReleaseItem
import app.solco.music.data.model.TrackReviewEntry
import app.solco.music.data.model.UwuTournament
import app.solco.music.data.remote.MatchedTrackResult
import app.solco.music.data.repository.ImportSummary
import app.solco.music.data.repository.SolcoRepository
import app.solco.music.data.repository.SolcoUiSnapshot
import app.solco.music.service.LocalScrobbleBus
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

class SolcoViewModel(app: Application) : AndroidViewModel(app) {

    val repo = SolcoRepository.getInstance(app.applicationContext)
    val state: StateFlow<SolcoUiSnapshot> = repo.state

    private val _toast = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val toast: SharedFlow<String> = _toast.asSharedFlow()

    init {
        viewModelScope.launch {
            runCatching { repo.boot() }
        }
        viewModelScope.launch {
            LocalScrobbleBus.nowPlaying.collect { np ->
                repo.updateLocalNowPlaying(np)
            }
        }
        viewModelScope.launch {
            LocalScrobbleBus.scrobbles.collect {
                runCatching { repo.ingestLocalScrobblesFromDb(runMatcher = true, flushCloud = true) }
            }
        }
    }

    fun showToast(msg: String) {
        _toast.tryEmit(msg)
    }

    fun statsForPeriod(periodKey: String): PeriodStats = repo.statsForPeriod(periodKey)

    fun signIn(email: String, pass: String, onError: (String) -> Unit, onDone: () -> Unit) {
        viewModelScope.launch {
            runCatching { repo.signIn(email, pass) }
                .onSuccess { onDone() }
                .onFailure { onError(it.message ?: "Errore accesso") }
        }
    }

    fun signUp(email: String, pass: String, onError: (String) -> Unit, onDone: () -> Unit) {
        viewModelScope.launch {
            runCatching { repo.signUp(email, pass) }
                .onSuccess { onDone() }
                .onFailure { onError(it.message ?: "Errore registrazione") }
        }
    }

    fun sendPasswordReset(email: String, onSuccess: (String) -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            runCatching { repo.sendPasswordReset(email) }
                .onSuccess { onSuccess("Email di ripristino inviata!") }
                .onFailure { onError(it.message ?: "Errore invio email") }
        }
    }

    fun signOut() {
        viewModelScope.launch {
            runCatching { repo.signOut() }
        }
    }

    fun syncNow() {
        viewModelScope.launch {
            runCatching { repo.syncAll(runMatcher = true) }
                .onFailure { showToast(it.message ?: "Errore sincronizzazione") }
                .onSuccess {
                    val err = state.value.error
                    if (!err.isNullOrBlank()) showToast(err)
                    else showToast("Sincronizzazione completata")
                }
        }
    }

    fun runMatcherNow() {
        viewModelScope.launch {
            runCatching { repo.runSmartMatcher(maxItems = 120, force = true) }
                .onSuccess { showToast("Collegamento automatico completato") }
                .onFailure { showToast(it.message ?: "Errore collegamento automatico") }
        }
    }

    fun syncRecentAuto() {
        viewModelScope.launch {
            runCatching { repo.syncLastFmQuick() }
        }
    }

    fun refreshArtistImagesNow() {
        viewModelScope.launch {
            showToast("Aggiorno foto profilo artisti (Spotify + Deezer)…")
            runCatching { repo.refreshArtistImages(force = true) }
                .onSuccess { (updated, checked) ->
                    if (updated > 0) {
                        showToast("Aggiornate $updated foto profilo su $checked artisti!")
                    } else if (checked > 0) {
                        showToast("Controllati $checked artisti: foto già aggiornate!")
                    } else {
                        showToast("Nessun artista da aggiornare")
                    }
                }
                .onFailure { showToast(it.message ?: "Errore aggiornamento foto") }
        }
    }

    fun resolveUnknownTracksNow() {
        viewModelScope.launch {
            showToast("Risolvo brani e artisti senza nome…")
            runCatching { repo.resolveStubTracksAndArtists(force = true) }
                .onSuccess { showToast("Catalogo aggiornato!") }
                .onFailure { showToast(it.message ?: "Errore riparazione catalogo") }
        }
    }

    fun scanReleases(force: Boolean = true) {
        viewModelScope.launch {
            runCatching { repo.scanReleases(force = force) }
                .onFailure { showToast(it.message ?: "Errore scansione uscite") }
        }
    }

    fun setShowCalculatedAlbumScore(show: Boolean) {
        viewModelScope.launch {
            runCatching { repo.setShowCalculatedAlbumScore(show) }
        }
    }

    fun saveReview(
        entityType: String,
        entityId: String,
        rating: Double?,
        mood: Int?,
        text: String,
        day: String,
        tracks: Map<String, TrackReviewEntry>
    ) {
        viewModelScope.launch {
            runCatching { repo.saveReview(entityType, entityId, rating, mood, text, day, tracks) }
                .onSuccess { showToast("Recensione salvata") }
                .onFailure { showToast(it.message ?: "Errore salvataggio recensione") }
        }
    }

    fun deleteReview(id: String) {
        viewModelScope.launch {
            runCatching { repo.deleteReview(id) }
                .onSuccess { showToast("Recensione eliminata") }
                .onFailure { showToast(it.message ?: "Errore eliminazione recensione") }
        }
    }

    fun saveNote(entityType: String, entityId: String, text: String) {
        viewModelScope.launch {
            runCatching { repo.saveNote(entityType, entityId, text) }
                .onSuccess { showToast("Nota salvata") }
                .onFailure { showToast(it.message ?: "Errore salvataggio nota") }
        }
    }

    fun toggleDiscOff(albumId: String, discNum: Int) {
        viewModelScope.launch {
            runCatching { repo.toggleDiscOff(albumId, discNum) }
        }
    }

    fun ensureAlbumLoaded(albumId: String) {
        viewModelScope.launch {
            runCatching { repo.ensureAlbumLoaded(albumId) }
        }
    }

    fun openReleaseAlbum(item: ReleaseItem, onOpenAlbumId: (String) -> Unit, onFinished: () -> Unit = {}) {
        viewModelScope.launch {
            try {
                val id = runCatching { repo.openOrCreateReleaseAlbum(item) }.getOrNull()
                if (id != null) onOpenAlbumId(id)
                else showToast("Impossibile aprire questo album: prova dal link esterno")
            } finally {
                onFinished()
            }
        }
    }

    fun toggleSavedRelease(item: ReleaseItem) {
        viewModelScope.launch {
            runCatching { repo.toggleSavedRelease(item) }
        }
    }

    fun setTopTier(kind: String, entityId: String, tier: Int?) {
        viewModelScope.launch {
            runCatching { repo.setTopTier(kind, entityId, tier) }
        }
    }

    fun saveTournament(t: UwuTournament) {
        viewModelScope.launch {
            runCatching { repo.saveTournament(t) }
        }
    }

    fun deleteTournament(id: String) {
        viewModelScope.launch {
            runCatching { repo.deleteTournament(id) }
                .onSuccess { showToast("Torneo eliminato") }
        }
    }

    fun ignoreUnresolved(nameId: String) {
        viewModelScope.launch {
            runCatching { repo.ignoreUnresolvedName(nameId) }
                .onSuccess { showToast("Brano ignorato") }
        }
    }

    fun linkUnresolved(nameId: String, match: MatchedTrackResult) {
        viewModelScope.launch {
            runCatching { repo.manualLinkUnresolved(nameId, match) }
                .onSuccess { showToast("Collegato a ${match.title}") }
                .onFailure { showToast(it.message ?: "Errore collegamento brano") }
        }
    }

    fun linkUnresolvedToExisting(nameId: String, targetSongId: String, targetTitle: String) {
        viewModelScope.launch {
            runCatching { repo.linkUnresolvedToExistingSong(nameId, targetSongId) }
                .onSuccess { ok ->
                    if (ok) showToast("Collegato a $targetTitle")
                    else showToast("Impossibile collegare il brano")
                }
                .onFailure { showToast(it.message ?: "Errore collegamento brano") }
        }
    }

    fun linkExistingSongToSong(
        sourceSongId: String,
        sourceTitle: String,
        targetSongId: String,
        targetTitle: String
    ) {
        viewModelScope.launch {
            runCatching { repo.linkExistingSongToSong(sourceSongId, targetSongId) }
                .onSuccess { ok ->
                    if (ok) showToast("\"$sourceTitle\" collegato a \"$targetTitle\"")
                    else showToast("Impossibile collegare questi brani")
                }
                .onFailure { showToast(it.message ?: "Errore collegamento brani") }
        }
    }

    fun unlinkMergedTrack(targetTrackId: String, sourceTrackId: String, sourceLabel: String) {
        viewModelScope.launch {
            runCatching { repo.unlinkMergedTrack(targetTrackId, sourceTrackId) }
                .onSuccess { ok ->
                    if (ok) showToast("Scollegato: $sourceLabel")
                    else showToast("Collegamento non trovato")
                }
                .onFailure { showToast(it.message ?: "Errore scollegamento") }
        }
    }

    fun linkUnresolvedAsLocal(
        nameId: String,
        title: String,
        artistsInput: String,
        albumName: String,
        durationMs: Long
    ) {
        viewModelScope.launch {
            runCatching { repo.linkUnresolvedAsLocalTrack(nameId, title, artistsInput, albumName, durationMs) }
                .onSuccess { ok ->
                    if (ok) showToast("Salvato brano locale: ${title.trim()}")
                    else showToast("Inserisci almeno titolo e artista")
                }
                .onFailure { showToast(it.message ?: "Errore salvataggio brano locale") }
        }
    }

    fun updateLocalTrack(
        trackId: String,
        title: String,
        artistsInput: String,
        albumName: String,
        durationMs: Long
    ) {
        viewModelScope.launch {
            runCatching { repo.updateCustomLocalTrack(trackId, title, artistsInput, albumName, durationMs) }
                .onSuccess { ok ->
                    if (ok) showToast("Brano locale aggiornato")
                    else showToast("Inserisci almeno titolo e artista")
                }
                .onFailure { showToast(it.message ?: "Errore aggiornamento brano locale") }
        }
    }

    fun addManualPlay(trackId: String, trackTitle: String, count: Int = 1) {
        viewModelScope.launch {
            runCatching { repo.addManualTrackPlays(trackId, count) }
                .onSuccess { added ->
                    if (added > 0) {
                        showToast(if (added == 1) "+1 ascolto aggiunto a $trackTitle" else "+$added ascolti aggiunti a $trackTitle")
                    }
                }
                .onFailure { showToast(it.message ?: "Errore aggiunta ascolto") }
        }
    }

    fun addManualAlbumPlays(albumName: String, trackIds: List<String>) {
        viewModelScope.launch {
            runCatching { repo.addManualAlbumPlays(trackIds) }
                .onSuccess { added ->
                    if (added > 0) {
                        showToast("+$added ascolti aggiunti a $albumName")
                    }
                }
                .onFailure { showToast(it.message ?: "Errore aggiunta ascolti album") }
        }
    }

    fun removeLastManualPlay(songId: String, trackTitle: String) {
        viewModelScope.launch {
            runCatching { repo.removeLastManualTrackPlay(songId) }
                .onSuccess { ok ->
                    if (ok) showToast("-1 ascolto manuale rimosso da $trackTitle")
                    else showToast("Nessun ascolto manuale da rimuovere")
                }
                .onFailure { showToast(it.message ?: "Errore rimozione ascolto") }
        }
    }

    fun manualPlayCount(songId: String): Int = repo.manualPlayCountForSong(songId)

    suspend fun searchCandidates(artist: String, track: String, album: String): List<MatchedTrackResult> =
        repo.searchTrackCandidates(artist, track, album)

    fun saveListenBrainz(user: String, token: String, onDone: (String?) -> Unit) {
        viewModelScope.launch {
            runCatching { repo.saveListenBrainzConfig(user, token) }
                .onSuccess {
                    onDone(null)
                    showToast("ListenBrainz collegato (${it.name} · ${it.playcount} ascolti)")
                    runCatching { repo.syncAll(runMatcher = true) }
                }
                .onFailure { onDone(it.message ?: "Errore ListenBrainz") }
        }
    }

    fun disconnectListenBrainz() {
        viewModelScope.launch {
            runCatching { repo.disconnectListenBrainz() }
                .onSuccess { showToast("ListenBrainz scollegato (tutti gli ascolti passati restano salvati)") }
        }
    }

    fun saveLastFm(user: String, key: String, onDone: (String?) -> Unit) {
        viewModelScope.launch {
            runCatching { repo.saveLastFmConfig(user, key) }
                .onSuccess {
                    onDone(null)
                    showToast("Last.fm collegato (${it.name})")
                    runCatching { repo.syncAll(runMatcher = true) }
                }
                .onFailure { onDone(it.message ?: "Errore Last.fm") }
        }
    }

    fun disconnectLastFm() {
        viewModelScope.launch {
            runCatching { repo.disconnectLastFm() }
                .onSuccess { showToast("Last.fm scollegato (tutti gli ascolti passati restano salvati)") }
        }
    }

    fun saveSpotify(id: String, secret: String, onDone: (String?) -> Unit) {
        viewModelScope.launch {
            runCatching { repo.saveSpotifyConfig(id, secret) }
                .onSuccess { err ->
                    onDone(err)
                    if (err == null) showToast("Credenziali Spotify salvate")
                }
                .onFailure { onDone(it.message ?: "Errore Spotify") }
        }
    }

    fun saveGoals(goals: GoalsConfig) {
        viewModelScope.launch {
            runCatching { repo.saveGoalsConfig(goals) }
                .onSuccess { showToast("Obiettivi salvati") }
        }
    }

    fun toggleGoalsPause() {
        viewModelScope.launch {
            runCatching { repo.toggleGoalsPause() }
        }
    }

    fun importSpotifyHistory(uris: List<Uri>, onDone: (ImportSummary?, String?) -> Unit) {
        viewModelScope.launch {
            runCatching { repo.importSpotifyFiles(uris) }
                .onSuccess { summary ->
                    onDone(summary, null)
                    showToast("Importati ${summary.keptPlays} ascolti! Collego brani e album…")
                    runCatching { repo.runSmartMatcher(maxItems = 500, force = true) }
                }
                .onFailure { onDone(null, it.message ?: "Errore importazione") }
        }
    }
}
