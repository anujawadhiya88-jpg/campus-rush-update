package com.example.data

import androidx.annotation.Keep
import com.example.model.CustomizationCatalog
import com.example.model.PaymentLedgerEntry
import com.example.model.PlayerProgress
import com.example.model.RiderLoadout
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@Keep
@IgnoreExtraProperties
data class UserProgressDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val coins: Long = 120L,
    val revivalKeys: Long = 2L,
    val bestScore: Long = 0L,
    val bestTimeSeconds: Double = 0.0,
    val highestZoneReached: Long = 0L,
    val completedJourneys: Long = 0L,
    val bestStars: Long = 0L,
    val unlockedIds: List<String> = emptyList(),
    val riderId: String = "rider_alex",
    val helmetId: String = "helmet_teal",
    val outfitId: String = "outfit_coral",
    val bagId: String = "bag_canvas",
    val bikeId: String = "bike_commuter",
    val paintId: String = "paint_orange",
    val hornId: String = "horn_peep",
    val soundEnabled: Boolean = true,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun toPlayerProgress(ledger: List<PaymentLedgerEntry> = emptyList()): PlayerProgress {
        return PlayerProgress(
            coins = coins.toInt().coerceAtLeast(0),
            revivalKeys = revivalKeys.toInt().coerceAtLeast(0),
            bestScore = bestScore.toInt().coerceAtLeast(0),
            bestTimeSeconds = bestTimeSeconds.toFloat().coerceAtLeast(0f),
            highestZoneReached = highestZoneReached.toInt().coerceIn(0, 10),
            completedJourneys = completedJourneys.toInt().coerceAtLeast(0),
            bestStars = bestStars.toInt().coerceIn(0, 3),
            unlockedIds = CustomizationCatalog.freeStarterIds + unlockedIds.toSet(),
            loadout = RiderLoadout(
                riderId = riderId.ifBlank { "rider_alex" },
                helmetId = helmetId.ifBlank { "helmet_teal" },
                outfitId = outfitId.ifBlank { "outfit_coral" },
                bagId = bagId.ifBlank { "bag_canvas" },
                bikeId = bikeId.ifBlank { "bike_commuter" },
                paintId = paintId.ifBlank { "paint_orange" },
                hornId = hornId.ifBlank { "horn_peep" }
            ),
            soundEnabled = soundEnabled,
            paymentLedger = ledger
        )
    }
}

@Keep
@IgnoreExtraProperties
data class PaymentLedgerDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val timestampLabel: String = "",
    val packLabel: String = "",
    val keysAdded: Long = 0L,
    val grossAmountInr: Double = 0.0,
    val taxableBaseInr: Double = 0.0,
    val gstInr: Double = 0.0,
    val gatewayFeeInr: Double = 0.0,
    val netPayoutInr: Double = 0.0,
    val utrRef: String = "DEMO",
    val status: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
) {
    fun toDomain(): PaymentLedgerEntry {
        return PaymentLedgerEntry(
            id = id,
            timestampLabel = timestampLabel,
            packLabel = packLabel,
            keysAdded = keysAdded.toInt(),
            grossAmountInr = grossAmountInr,
            taxableBaseInr = taxableBaseInr,
            gstInr = gstInr,
            gatewayFeeInr = gatewayFeeInr,
            netPayoutInr = netPayoutInr,
            utrRef = utrRef,
            status = status
        )
    }
}

@Keep
@IgnoreExtraProperties
data class RunRecordDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val mode: String = "STORY_TO_COLLEGE",
    val distanceMeters: Long = 0L,
    val score: Long = 0L,
    val coinsCollected: Long = 0L,
    val timeSeconds: Double = 0.0,
    val zoneReached: String = "HOME_COLONY",
    val victory: Boolean = false,
    val grade: String = "C",
    val stars: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null
)
