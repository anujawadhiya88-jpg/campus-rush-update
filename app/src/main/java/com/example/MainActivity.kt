package com.example

import android.content.pm.ActivityInfo
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.auth.authStateFlow
import com.example.auth.signOutFromApp
import com.example.data.FirestoreProgressRepository
import com.example.data.ProgressRepository
import com.example.model.AppScreen
import com.example.model.GameMode
import com.example.ui.components.InstallQrDialog
import com.example.ui.components.KeyShopDialog
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.GameScreen
import com.example.ui.screens.GarageScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.RouteMapScreen
import com.example.ui.theme.CampusRushTheme
import com.example.ui.theme.CreamCanvas
import com.example.viewmodel.GameViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            CampusRushTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = CreamCanvas
                ) {
                    AppContent(activity = this)
                }
            }
        }
    }
}

@Composable
private fun AppContent(activity: ComponentActivity) {
    val auth = remember { Firebase.auth }
    val currentUser by auth.authStateFlow().collectAsStateWithLifecycle(initialValue = auth.currentUser)
    val user = currentUser

    if (user == null) {
        AuthScreen(onAuthSuccess = { /* AuthStateListener updates currentUser */ })
    } else {
        key(user.uid) {
            AuthenticatedCampusRushApp(
                activity = activity,
                user = user
            )
        }
    }
}

@Composable
private fun AuthenticatedCampusRushApp(
    activity: ComponentActivity,
    user: FirebaseUser
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val viewModel: GameViewModel = viewModel(
        key = user.uid,
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY]) {
                    "APPLICATION_KEY missing from CreationExtras"
                }
                val databaseId = app.getString(R.string.firestore_database_id)
                val db = FirebaseFirestore.getInstance(databaseId)
                val repository = FirestoreProgressRepository(
                    db = db,
                    localSeed = ProgressRepository(app.applicationContext)
                )
                GameViewModel(
                    repository = repository,
                    currentUserId = user.uid
                )
            }
        }
    )

    val screen by viewModel.currentScreen.collectAsStateWithLifecycle()
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    val mode by viewModel.selectedMode.collectAsStateWithLifecycle()
    val garageMessage by viewModel.garageMessage.collectAsStateWithLifecycle()
    val showKeyShop by viewModel.showKeyShop.collectAsStateWithLifecycle()
    val keyShopMessage by viewModel.keyShopMessage.collectAsStateWithLifecycle()
    val preferLandscape by viewModel.preferLandscape.collectAsStateWithLifecycle()
    val showInstallQr by viewModel.showInstallQr.collectAsStateWithLifecycle()
    val syncError by viewModel.syncErrorMessage.collectAsStateWithLifecycle()

    LaunchedEffect(preferLandscape) {
        activity.requestedOrientation = if (preferLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = screen,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "screen_transition"
        ) { target ->
            when (target) {
                AppScreen.HOME -> HomeScreen(
                    progress = progress,
                    accountLabel = user.displayName?.takeIf { it.isNotBlank() } ?: user.email,
                    syncError = syncError,
                    onDismissSyncError = viewModel::dismissSyncError,
                    onSignOut = {
                        signOutFromApp(
                            credentialManager = credentialManager,
                            scope = scope
                        )
                    },
                    onPlayStory = { viewModel.startGame(GameMode.STORY_TO_COLLEGE) },
                    onPlayEndless = { viewModel.startGame(GameMode.ENDLESS_RUSH) },
                    onOpenGarage = { viewModel.navigateTo(AppScreen.GARAGE) },
                    onOpenRouteMap = { viewModel.navigateTo(AppScreen.ROUTE_MAP) },
                    onOpenKeyShop = viewModel::openKeyShop,
                    onOpenInstallQr = viewModel::openInstallQr,
                    onToggleRotation = viewModel::toggleRotation,
                    onToggleSound = viewModel::toggleSound
                )
                AppScreen.GAME -> GameScreen(
                    mode = mode,
                    progress = progress,
                    audioEngine = viewModel.audioEngine,
                    onRunFinished = viewModel::recordRunResult,
                    onSpendKeyToRevive = viewModel::spendKeyToRevive,
                    onOpenKeyShop = viewModel::openKeyShop,
                    onToggleRotation = viewModel::toggleRotation,
                    onExitHome = viewModel::navigateBack,
                    onToggleSound = viewModel::toggleSound,
                    onSwitchToEndless = { viewModel.startGame(GameMode.ENDLESS_RUSH) }
                )
                AppScreen.GARAGE -> GarageScreen(
                    progress = progress,
                    feedbackMessage = garageMessage,
                    onSelectOption = viewModel::selectOrPurchase,
                    onClearMessage = viewModel::clearGarageMessage,
                    onPlayNow = { viewModel.startGame(GameMode.STORY_TO_COLLEGE) },
                    onBack = viewModel::navigateBack
                )
                AppScreen.ROUTE_MAP -> RouteMapScreen(
                    progress = progress,
                    onPlayStory = { viewModel.startGame(GameMode.STORY_TO_COLLEGE) },
                    onBack = viewModel::navigateBack
                )
            }
        }

        if (showKeyShop) {
            KeyShopDialog(
                coins = progress.coins,
                keys = progress.revivalKeys,
                paymentLedger = progress.paymentLedger,
                message = keyShopMessage,
                onBuyTenKeys = viewModel::buyTenKeysPack,
                onExchangeCoins = viewModel::exchangeCoinsForKey,
                onClearMessage = viewModel::clearKeyShopMessage,
                onDismiss = viewModel::closeKeyShop
            )
        }

        if (showInstallQr) {
            InstallQrDialog(onDismiss = viewModel::closeInstallQr)
        }
    }
}
