package com.example.data

import android.content.Context
import com.example.R
import com.example.model.CustomizationCatalog
import com.example.model.PaymentLedgerEntry
import com.example.model.PlayerProgress
import com.example.model.RiderLoadout
import com.example.model.RunSummary
import com.example.model.TaxBreakdown
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class FirestoreProgressRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth,
    private val localSeed: ProgressRepository? = null
) {
    constructor(context: Context) : this(
        db = FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        ),
        localSeed = ProgressRepository(context.applicationContext)
    )

    private fun requireUserId(expectedUserId: String? = null): String {
        val uid = auth.currentUser?.uid
        if (uid.isNullOrBlank()) {
            throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
        }
        if (expectedUserId != null && uid != expectedUserId) {
            throw IllegalStateException("Signed-in user changed; refusing cross-user access.")
        }
        return uid
    }

    private fun userDocRef(uid: String) = db.collection("users").document(uid)

    fun observeProgress(userId: String): Flow<PlayerProgress> = flow {
        val uid = requireUserId(userId)
        val userPath = "users/$uid"
        val ledgerPath = "users/$uid/payment_ledger"

        val profileFlow: Flow<UserProgressDoc?> = userDocRef(uid)
            .snapshots()
            .map { snapshot ->
                if (!snapshot.exists()) {
                    null
                } else {
                    snapshot.toObject(
                        UserProgressDoc::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
            }
            .catch { error ->
                logFlowErrorIfActive(uid, error, OperationType.GET, userPath)
                throw error
            }

        val ledgerFlow: Flow<List<PaymentLedgerEntry>> = userDocRef(uid)
            .collection("payment_ledger")
            .snapshots()
            .map { querySnapshot ->
                querySnapshot.toObjects(
                    PaymentLedgerDoc::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                )
                    .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
                    .take(25)
                    .map { it.toDomain() }
            }
            .catch { error ->
                logFlowErrorIfActive(uid, error, OperationType.LIST, ledgerPath)
                throw error
            }

        emitAll(
            combine(profileFlow, ledgerFlow) { profile, ledger ->
                profile?.toPlayerProgress(ledger) ?: PlayerProgress(paymentLedger = ledger)
            }
        )
    }

    private fun logFlowErrorIfActive(
        uid: String,
        error: Throwable,
        operationType: OperationType,
        path: String
    ) {
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) return
        val exceptionToLog = firestoreError ?: (error as? Exception)
        if (exceptionToLog != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(exceptionToLog, operationType, path)
        }
    }

    suspend fun ensureProfileInitialized(userId: String): Result<Unit> {
        var docPath = "users/$userId"
        return try {
            val uid = requireUserId(userId)
            val docRef = userDocRef(uid)
            docPath = docRef.path
            val snapshot = docRef.get().await()
            if (!snapshot.exists()) {
                val seed = localSeed?.progressFlow?.firstOrNull() ?: PlayerProgress()
                val unlocked = (CustomizationCatalog.freeStarterIds + seed.unlockedIds)
                    .toList()
                    .take(100)
                val payload = mapOf(
                    "userId" to uid,
                    "coins" to seed.coins.toLong().coerceIn(0L, 100000000L),
                    "revivalKeys" to seed.revivalKeys.toLong().coerceIn(0L, 100000L),
                    "bestScore" to seed.bestScore.toLong().coerceIn(0L, 100000000L),
                    "bestTimeSeconds" to seed.bestTimeSeconds.toDouble().coerceIn(0.0, 86400.0),
                    "highestZoneReached" to seed.highestZoneReached.toLong().coerceIn(0L, 10L),
                    "completedJourneys" to seed.completedJourneys.toLong().coerceIn(0L, 1000000L),
                    "bestStars" to seed.bestStars.toLong().coerceIn(0L, 3L),
                    "unlockedIds" to unlocked,
                    "riderId" to seed.loadout.riderId.take(64).ifBlank { "rider_alex" },
                    "helmetId" to seed.loadout.helmetId.take(64).ifBlank { "helmet_teal" },
                    "outfitId" to seed.loadout.outfitId.take(64).ifBlank { "outfit_coral" },
                    "bagId" to seed.loadout.bagId.take(64).ifBlank { "bag_canvas" },
                    "bikeId" to seed.loadout.bikeId.take(64).ifBlank { "bike_commuter" },
                    "paintId" to seed.loadout.paintId.take(64).ifBlank { "paint_orange" },
                    "hornId" to seed.loadout.hornId.take(64).ifBlank { "horn_peep" },
                    "soundEnabled" to seed.soundEnabled,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                docRef.set(payload).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun recordRun(userId: String, summary: RunSummary): Result<Unit> {
        var docPath = "users/$userId"
        return try {
            val uid = requireUserId(userId)
            val userRef = userDocRef(uid)
            val runRef = userRef.collection("runs").document()
            docPath = userRef.path

            val safeStars = summary.stars.coerceIn(0, 3)
            val bonusCoins = if (summary.victory) 80 + safeStars * 20 else 0
            val runPayload = mapOf(
                "userId" to uid,
                "mode" to summary.mode.name,
                "distanceMeters" to summary.distanceMeters.toLong().coerceIn(0L, 1000000L),
                "score" to summary.score.toLong().coerceIn(0L, 100000000L),
                "coinsCollected" to summary.coinsCollected.toLong().coerceIn(0L, 1000000L),
                "timeSeconds" to summary.timeSeconds.toDouble().coerceIn(0.0, 86400.0),
                "zoneReached" to summary.zoneReached.name,
                "victory" to summary.victory,
                "grade" to summary.grade.take(8).ifBlank { "C" },
                "stars" to safeStars.toLong(),
                "createdAt" to FieldValue.serverTimestamp()
            )

            db.runTransaction { tx ->
                val snap = tx.get(userRef)
                val currentCoins = snap.getLong("coins") ?: 120L
                val currentBestScore = snap.getLong("bestScore") ?: 0L
                val currentHighestZone = snap.getLong("highestZoneReached") ?: 0L
                val currentCompleted = snap.getLong("completedJourneys") ?: 0L
                val currentBestTime = snap.getDouble("bestTimeSeconds") ?: 0.0
                val currentBestStars = snap.getLong("bestStars") ?: 0L

                val updates = mutableMapOf<String, Any>(
                    "coins" to (currentCoins + summary.coinsCollected + bonusCoins).coerceIn(0L, 100000000L),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (summary.score.toLong() > currentBestScore) {
                    updates["bestScore"] = summary.score.toLong().coerceIn(0L, 100000000L)
                }
                if (summary.zoneReached.index.toLong() > currentHighestZone) {
                    updates["highestZoneReached"] = summary.zoneReached.index.toLong().coerceIn(0L, 10L)
                }
                if (summary.victory) {
                    updates["completedJourneys"] = (currentCompleted + 1L).coerceIn(0L, 1000000L)
                    val timeDouble = summary.timeSeconds.toDouble().coerceIn(0.0, 86400.0)
                    if (currentBestTime <= 0.0 || timeDouble < currentBestTime) {
                        updates["bestTimeSeconds"] = timeDouble
                    }
                    if (safeStars.toLong() > currentBestStars) {
                        updates["bestStars"] = safeStars.toLong()
                    }
                }
                tx.update(userRef, updates)
                tx.set(runRef, runPayload)
            }.await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun saveLoadout(userId: String, loadout: RiderLoadout): Result<Unit> {
        var docPath = "users/$userId"
        return try {
            val uid = requireUserId(userId)
            val userRef = userDocRef(uid)
            docPath = userRef.path
            userRef.update(
                mapOf(
                    "riderId" to loadout.riderId.take(64).ifBlank { "rider_alex" },
                    "helmetId" to loadout.helmetId.take(64).ifBlank { "helmet_teal" },
                    "outfitId" to loadout.outfitId.take(64).ifBlank { "outfit_coral" },
                    "bagId" to loadout.bagId.take(64).ifBlank { "bag_canvas" },
                    "bikeId" to loadout.bikeId.take(64).ifBlank { "bike_commuter" },
                    "paintId" to loadout.paintId.take(64).ifBlank { "paint_orange" },
                    "hornId" to loadout.hornId.take(64).ifBlank { "horn_peep" },
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun unlockAndEquip(
        userId: String,
        itemId: String,
        cost: Int,
        newLoadout: RiderLoadout
    ): Result<Boolean> {
        var docPath = "users/$userId"
        return try {
            val uid = requireUserId(userId)
            require(itemId.isNotBlank() && itemId.length <= 64) { "Invalid item ID" }
            require(cost >= 0) { "Item cost cannot be negative" }
            val userRef = userDocRef(uid)
            docPath = userRef.path

            val unlockedSuccess = db.runTransaction { tx ->
                val snap = tx.get(userRef)
                val currentCoins = snap.getLong("coins") ?: 120L
                val existingUnlocked = (snap.get("unlockedIds") as? List<*>)
                    ?.filterIsInstance<String>()
                    ?.toSet()
                    ?: emptySet()
                val unlocked = existingUnlocked + CustomizationCatalog.freeStarterIds

                if (itemId in unlocked || currentCoins >= cost.toLong()) {
                    val updatedUnlocked = (unlocked + itemId).toList().take(100)
                    val updatedCoins = if (itemId in unlocked) {
                        currentCoins
                    } else {
                        (currentCoins - cost.toLong()).coerceAtLeast(0L)
                    }
                    tx.update(
                        userRef,
                        mapOf(
                            "coins" to updatedCoins.coerceIn(0L, 100000000L),
                            "unlockedIds" to updatedUnlocked,
                            "riderId" to newLoadout.riderId.take(64).ifBlank { "rider_alex" },
                            "helmetId" to newLoadout.helmetId.take(64).ifBlank { "helmet_teal" },
                            "outfitId" to newLoadout.outfitId.take(64).ifBlank { "outfit_coral" },
                            "bagId" to newLoadout.bagId.take(64).ifBlank { "bag_canvas" },
                            "bikeId" to newLoadout.bikeId.take(64).ifBlank { "bike_commuter" },
                            "paintId" to newLoadout.paintId.take(64).ifBlank { "paint_orange" },
                            "hornId" to newLoadout.hornId.take(64).ifBlank { "horn_peep" },
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                    true
                } else {
                    false
                }
            }.await()

            Result.success(unlockedSuccess)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun setSoundEnabled(userId: String, enabled: Boolean): Result<Unit> {
        var docPath = "users/$userId"
        return try {
            val uid = requireUserId(userId)
            val userRef = userDocRef(uid)
            docPath = userRef.path
            userRef.update(
                mapOf(
                    "soundEnabled" to enabled,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun addPurchasedKeys(
        userId: String,
        amount: Int = 10,
        utrRef: String = "DEMO"
    ): Result<Unit> {
        var docPath = "users/$userId"
        return try {
            val uid = requireUserId(userId)
            require(amount in 1..1000) { "Key amount must be between 1 and 1000" }
            val breakdown = TaxBreakdown.forGrossAmount(80.0)
            val dateFormat = SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault())
            val safeUtr = utrRef.filter { it.isLetterOrDigit() }.take(16).ifBlank { "DEMO" }

            val userRef = userDocRef(uid)
            val ledgerRef = userRef.collection("payment_ledger").document()
            docPath = userRef.path

            val ledgerPayload = mapOf(
                "userId" to uid,
                "timestampLabel" to dateFormat.format(Date()).take(64),
                "packLabel" to "$amount Revival Keys".take(64),
                "keysAdded" to amount.toLong(),
                "grossAmountInr" to breakdown.grossAmountInr,
                "taxableBaseInr" to breakdown.taxableBaseInr,
                "gstInr" to breakdown.totalGstInr,
                "gatewayFeeInr" to breakdown.gatewayFeeInr,
                "netPayoutInr" to breakdown.netPayoutInr,
                "utrRef" to safeUtr,
                "status" to "Pending Verification (Demo)",
                "createdAt" to FieldValue.serverTimestamp()
            )

            db.runTransaction { tx ->
                val snap = tx.get(userRef)
                val currentKeys = snap.getLong("revivalKeys") ?: 2L
                tx.update(
                    userRef,
                    mapOf(
                        "revivalKeys" to (currentKeys + amount.toLong()).coerceIn(0L, 100000L),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
                tx.set(ledgerRef, ledgerPayload)
            }.await()

            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun exchangeCoinsForKey(
        userId: String,
        coinCost: Int = 1000,
        keysToAdd: Int = 1
    ): Result<Boolean> {
        var docPath = "users/$userId"
        return try {
            val uid = requireUserId(userId)
            require(coinCost > 0 && keysToAdd in 1..100) { "Invalid exchange parameters" }
            val userRef = userDocRef(uid)
            docPath = userRef.path

            val exchanged = db.runTransaction { tx ->
                val snap = tx.get(userRef)
                val currentCoins = snap.getLong("coins") ?: 120L
                val currentKeys = snap.getLong("revivalKeys") ?: 2L
                if (currentCoins >= coinCost.toLong()) {
                    tx.update(
                        userRef,
                        mapOf(
                            "coins" to (currentCoins - coinCost.toLong()).coerceIn(0L, 100000000L),
                            "revivalKeys" to (currentKeys + keysToAdd.toLong()).coerceIn(0L, 100000L),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                    true
                } else {
                    false
                }
            }.await()
            Result.success(exchanged)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun spendRevivalKey(userId: String): Result<Boolean> {
        var docPath = "users/$userId"
        return try {
            val uid = requireUserId(userId)
            val userRef = userDocRef(uid)
            docPath = userRef.path

            val spent = db.runTransaction { tx ->
                val snap = tx.get(userRef)
                val currentKeys = snap.getLong("revivalKeys") ?: 2L
                if (currentKeys > 0L) {
                    tx.update(
                        userRef,
                        mapOf(
                            "revivalKeys" to (currentKeys - 1L).coerceIn(0L, 100000L),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                    true
                } else {
                    false
                }
            }.await()
            Result.success(spent)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }
}
