package com.bledf.app.ble

import java.util.Locale
import java.util.regex.Pattern

data class BondedDevice(val address: String, val name: String?)

data class LastTargetAdvert(
    val address: String,
    val name: String?,
    val connectable: Boolean,
)

enum class GattTargetSource { PICKED_ADDRESS, BONDED_NAME, LAST_ADVERT }

data class GattTargetLookup(
    val address: String?,
    val source: GattTargetSource?,
    val reason: GattFailureReason?,
)

object GattTargetResolver {
    private val MAC = Pattern.compile("([0-9a-f]{2}:){5}[0-9a-f]{2}", Pattern.CASE_INSENSITIVE)

    fun resolve(
        pickedAddress: String?,
        targetNameTokens: Set<String>,
        bonded: List<BondedDevice>,
        lastAdvert: LastTargetAdvert?,
    ): GattTargetLookup {
        pickedAddress?.trim()?.takeIf { MAC.matcher(it).matches() }?.let { mac ->
            return GattTargetLookup(mac.uppercase(Locale.US), GattTargetSource.PICKED_ADDRESS, null)
        }
        if (targetNameTokens.isNotEmpty()) {
            bonded.firstOrNull { dev -> nameMatches(dev.name, targetNameTokens) }?.let { dev ->
                return GattTargetLookup(
                    dev.address.uppercase(Locale.US),
                    GattTargetSource.BONDED_NAME,
                    null,
                )
            }
        }
        lastAdvert?.let { ad ->
            return GattTargetLookup(
                ad.address.uppercase(Locale.US),
                GattTargetSource.LAST_ADVERT,
                null,
            )
        }
        val reason = if (targetNameTokens.isEmpty() && pickedAddress.isNullOrBlank()) {
            GattFailureReason.NO_TARGET_SELECTED
        } else {
            GattFailureReason.TARGET_NOT_FOUND
        }
        return GattTargetLookup(null, null, reason)
    }

    private fun nameMatches(name: String?, tokens: Set<String>): Boolean {
        if (name.isNullOrBlank()) return false
        val n = name.lowercase(Locale.US)
        return tokens.any { t ->
            val tok = t.lowercase(Locale.US)
            n == tok || n.contains(tok)
        }
    }
}