package com.example.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.audio.GameAudioEngine
import com.example.data.FirestoreProgressRepository
import com.example.data.UiState
import com.example.model.AppScreen
import com.example.model.CustomOption
import com.example.model.CustomizationCategory
import com.example.model.GameMode
import com.example.model.PlayerProgress
import com.example.model.RunSummary
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class GameViewModel(
    private val repository: FirestoreProgressRepository,
    private val currentUserId: String,
    val audioEngine: GameAudioEngine = GameAudioEngine()
) : ViewModel() {

    private val _syncErrorMessage = MutableStateFlow<String?>(null)
    val syncErrorMessage: StateFlow<String?> = _syncErrorMessage.asStateFlow()

    // Two-tier Flow unwrapping: unwrap CancellationException cause to FirebaseFirestoreException
    // before emitting UiState.Error; re-throw pure coroutine cancellation.
    val progressUiState: StateFlow<UiState<PlayerProgress>> = repository.observeProgress(currentUserId)
        .map<PlayerProgress, UiState<PlayerProgress>> { UiState.Success(it) }
        .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            val rootError = firestoreError ?: error
            Log.w(TAG, "Error observing player progress", rootError)
            emit(UiState.Error(rootError.localizedMessage ?: "Cloud sync unavailable"))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = UiState.Loading
        )

    private val _progress = MutableStateFlow(PlayerProgress())
    val progress: StateFlow<PlayerProgress> = _progress.asStateFlow()

    private val _currentScreen = MutableStateFlow(AppScreen.HOME)
    val currentScreen: StateFlow<AppScreen> = _currentScreen.asStateFlow()

    private val _selectedMode = MutableStateFlow(GameMode.STORY_TO_COLLEGE)
    val selectedMode: StateFlow<GameMode> = _selectedMode.asStateFlow()

    private val _garageMessage = MutableStateFlow<String?>(null)
    val garageMessage: StateFlow<String?> = _garageMessage.asStateFlow()

    private val _showKeyShop = MutableStateFlow(false)
    val showKeyShop: StateFlow<Boolean> = _showKeyShop.asStateFlow()

    private val _keyShopMessage = MutableStateFlow<String?>(null)
    val keyShopMessage: StateFlow<String?> = _keyShopMessage.asStateFlow()

    private val _preferLandscape = MutableStateFlow(false)
    val preferLandscape: StateFlow<Boolean> = _preferLandscape.asStateFlow()

    private val _showInstallQr = MutableStateFlow(false)
    val showInstallQr: StateFlow<Boolean> = _showInstallQr.asStateFlow()

    init {
        viewModelScope.launch {
            repository.ensureProfileInitialized(currentUserId)
                .onFailure { error ->
                    _syncErrorMessage.value = error.localizedMessage ?: "Could not initialize cloud profile."
                }
        }
        viewModelScope.launch {
            progressUiState.collect { state ->
                when (state) {
                    is UiState.Success -> {
                        _progress.value = state.data
                        audioEngine.soundEnabled = state.data.soundEnabled
                        _syncErrorMessage.value = null
                    }
                    is UiState.Error -> {
                        _syncErrorMessage.value = state.message
                    }
                    UiState.Loading -> Unit
                }
            }
        }
    }

    fun dismissSyncError() {
        _syncErrorMessage.value = null
    }

    fun startGame(mode: GameMode) {
        _selectedMode.value = mode
        _currentScreen.value = AppScreen.GAME
    }

    fun navigateTo(screen: AppScreen) {
        _garageMessage.value = null
        _currentScreen.value = screen
    }

    fun navigateBack() {
        _garageMessage.value = null
        _currentScreen.value = AppScreen.HOME
    }

    fun toggleSound() {
        val next = !_progress.value.soundEnabled
        audioEngine.soundEnabled = next
        viewModelScope.launch {
            repository.setSoundEnabled(currentUserId, next)
                .onFailure { error ->
                    _syncErrorMessage.value = error.localizedMessage ?: "Failed to save sound preference."
                }
        }
    }

    fun toggleRotation() {
        _preferLandscape.value = !_preferLandscape.value
    }

    fun openKeyShop() {
        _keyShopMessage.value = null
        _showKeyShop.value = true
    }

    fun closeKeyShop() {
        _showKeyShop.value = false
        _keyShopMessage.value = null
    }

    fun openInstallQr() {
        _showInstallQr.value = true
    }

    fun closeInstallQr() {
        _showInstallQr.value = false
    }

    fun clearKeyShopMessage() {
        _keyShopMessage.value = null
    }

    fun buyTenKeysPack(utrInput: String = "") {
        val trimmed = utrInput.trim()
        if (trimmed.isNotEmpty() && !trimmed.matches(Regex("^\\d{12}$"))) {
            _keyShopMessage.value = "Enter a valid 12-digit UPI UTR number (or leave blank for demo)."
            return
        }
        val ref = trimmed.ifEmpty { "DEMO" }
        viewModelScope.launch {
            repository.addPurchasedKeys(currentUserId, amount = 10, utrRef = ref)
                .onSuccess {
                    audioEngine.playKeyPurchased()
                    _keyShopMessage.value = if (ref == "DEMO") {
                        "Added 10 Keys! (Demo ledger recorded — Est. net payout ₹66.20)"
                    } else {
                        "Added 10 Keys! UTR $ref logged as pending verification."
                    }
                }
                .onFailure { error ->
                    _keyShopMessage.value = error.localizedMessage ?: "Could not save keys to cloud."
                }
        }
    }

    fun exchangeCoinsForKey() {
        viewModelScope.launch {
            repository.exchangeCoinsForKey(currentUserId, coinCost = 1000, keysToAdd = 1)
                .onSuccess { ok ->
                    if (ok) {
                        audioEngine.playKeyPurchased()
                        _keyShopMessage.value = "Exchanged 1,000 coins for 1 Key!"
                    } else {
                        val needed = (1000 - _progress.value.coins).coerceAtLeast(1)
                        _keyShopMessage.value = "Need $needed more coins to exchange!"
                    }
                }
                .onFailure { error ->
                    _keyShopMessage.value = error.localizedMessage ?: "Could not complete exchange."
                }
        }
    }

    fun spendKeyToRevive(onRevived: () -> Unit) {
        viewModelScope.launch {
            repository.spendRevivalKey(currentUserId)
                .onSuccess { spent ->
                    if (spent) {
                        audioEngine.playRevive()
                        onRevived()
                    } else {
                        openKeyShop()
                    }
                }
                .onFailure { error ->
                    _syncErrorMessage.value = error.localizedMessage ?: "Could not spend revival key."
                }
        }
    }

    fun recordRunResult(summary: RunSummary) {
        viewModelScope.launch {
            repository.recordRun(currentUserId, summary)
                .onFailure { error ->
                    _syncErrorMessage.value = error.localizedMessage ?: "Could not sync run result."
                }
        }
    }

    fun selectOrPurchase(category: CustomizationCategory, option: CustomOption) {
        val current = _progress.value
        val isUnlocked = option.id in current.unlockedIds
        val updatedLoadout = current.loadout.withOption(category, option.id)

        if (isUnlocked) {
            viewModelScope.launch {
                repository.saveLoadout(currentUserId, updatedLoadout)
                    .onSuccess {
                        if (category == CustomizationCategory.HORN) {
                            audioEngine.playHorn(option.id)
                        } else {
                            audioEngine.playCoin()
                        }
                        _garageMessage.value = "${option.label} equipped!"
                    }
                    .onFailure { error ->
                        _garageMessage.value = error.localizedMessage ?: "Could not save loadout."
                    }
            }
        } else if (current.coins >= option.cost) {
            viewModelScope.launch {
                repository.unlockAndEquip(currentUserId, option.id, option.cost, updatedLoadout)
                    .onSuccess { ok ->
                        if (ok) {
                            if (category == CustomizationCategory.HORN) {
                                audioEngine.playHorn(option.id)
                            } else {
                                audioEngine.playPowerUp()
                            }
                            _garageMessage.value = "Unlocked ${option.label}!"
                        } else {
                            val need = (option.cost - _progress.value.coins).coerceAtLeast(1)
                            _garageMessage.value = "Need $need more coins to unlock ${option.label}"
                        }
                    }
                    .onFailure { error ->
                        _garageMessage.value = error.localizedMessage ?: "Could not unlock item."
                    }
            }
        } else {
            val need = option.cost - current.coins
            _garageMessage.value = "Need $need more coins to unlock ${option.label}"
        }
    }

    fun clearGarageMessage() {
        _garageMessage.value = null
    }

    private companion object {
        const val TAG = "GameViewModel"
        const val STOP_TIMEOUT_MILLIS = 5000L
    }
}
