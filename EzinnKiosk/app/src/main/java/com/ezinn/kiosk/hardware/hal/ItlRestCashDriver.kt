package com.ezinn.kiosk.hardware.hal

import com.ezinn.kiosk.domain.model.DeviceHealthState
import com.ezinn.kiosk.domain.model.DeviceType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Real ITL Spectral Payout / NV200 Cash Module Driver talking to ITL's official
 * Android-REST-API-V1.5.1.apk running at http://127.0.0.1:5000/api.
 * Enforces strict single-currency channel inhibits (USD or EUR only) and 200ms status polling.
 */
class ItlRestCashDriver(
    private val baseUrl: String = "http://127.0.0.1:5000/api",
    private val username: String = "admin",
    private val password: String = "password"
) : BaseDeviceActor(DeviceType.ITL_CASH_MODULE) {

    companion object {
        const val RECYCLER_MAX_NOTES = 80
        const val CASHBOX_MAX_NOTES = 1000
        val USD_DENOMS_CENTS = listOf(100L, 200L, 500L, 1000L, 2000L, 5000L, 10000L)
        val EUR_DENOMS_CENTS = listOf(500L, 1000L, 2000L, 5000L, 10000L, 20000L, 50000L)
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .writeTimeout(4, TimeUnit.SECONDS)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    @Volatile
    private var bearerToken: String? = null

    @Volatile
    private var deviceId: String? = null

    data class CashPollEvent(
        val type: String, // STORED | STACKED | ESCROW | REJECTED | FRAUD_ATTEMPT | DISPENSED | INCOMPLETE_PAYOUT | JAMMED | STATUS
        val currencyCode: String,
        val valueCents: Long,
        val message: String
    )

    suspend fun probeAndConnect(): Boolean = execute {
        try {
            if (!authenticate()) {
                updateState(DeviceHealthState.DISCONNECTED, "ITL REST service offline @ 127.0.0.1:5000")
                return@execute false
            }
            if (deviceId == null) {
                val usbPorts = getConnectedUsbPorts()
                val port = usbPorts.firstOrNull() ?: 0
                if (!openConnection(port)) {
                    updateState(DeviceHealthState.FAULTED, "ITL OpenConnection failed on USB port $port")
                    return@execute false
                }
            }
            updateState(DeviceHealthState.READY, "Connected ITL Spectral Payout (${deviceId ?: "USB/RS232"} • 80-note recycler / 1000 cashbox)")
            true
        } catch (e: Exception) {
            updateState(DeviceHealthState.DISCONNECTED, "ITL unreachable: ${e.message}")
            false
        }
    }

    suspend fun startCashAcceptance(currencyCode: String, inhibitedDenomsCents: LongArray): Boolean = execute {
        isBusyInTransaction = true
        try {
            if (deviceId == null && !probeInline()) return@execute false
            val dev = deviceId ?: return@execute false

            // Strictly allow ONLY chosen currency (USD $1..$100 or EUR €5..€500); inhibit the opposite currency & blocked denoms
            val inhibitSet = inhibitedDenomsCents.toSet()

            val toInhibit = mutableListOf<String>()
            val toAllow = mutableListOf<String>()

            USD_DENOMS_CENTS.forEach { v ->
                val token = "$v USD"
                if (currencyCode != "USD" || v in inhibitSet) toInhibit.add(token) else toAllow.add(token)
            }
            EUR_DENOMS_CENTS.forEach { v ->
                val token = "$v EUR"
                if (currencyCode != "EUR" || v in inhibitSet) toInhibit.add(token) else toAllow.add(token)
            }

            if (toInhibit.isNotEmpty()) setDenominationInhibits(dev, toInhibit, inhibit = true)
            if (toAllow.isNotEmpty()) setDenominationInhibits(dev, toAllow, inhibit = false)

            postNoBody("/CashDevice/EnableAcceptor?deviceID=$dev")
            postNoBody("/CashDevice/EnablePayout?deviceID=$dev")
            updateState(DeviceHealthState.BUSY, "Accepting $currencyCode banknotes")
            true
        } catch (e: Exception) {
            updateState(DeviceHealthState.FAULTED, "ITL start failed: ${e.message}")
            false
        }
    }

    suspend fun stopCashAcceptance(): Unit = execute {
        try {
            val dev = deviceId ?: return@execute
            postNoBody("/CashDevice/DisableAcceptor?deviceID=$dev")
            updateState(DeviceHealthState.READY, "Acceptor idle ($dev)")
        } catch (_: Exception) {
        } finally {
            isBusyInTransaction = false
        }
    }

    suspend fun pollStatusEvents(): List<CashPollEvent> = execute {
        val dev = deviceId ?: return@execute emptyList()
        val resBody = get("/CashDevice/GetDeviceStatus?deviceID=$dev") ?: return@execute emptyList()
        val arr = JSONArray(resBody)
        val out = mutableListOf<CashPollEvent>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val respType = obj.optString("type")
            if (respType == "CashEventResponse") {
                out.add(
                    CashPollEvent(
                        type = obj.optString("eventTypeAsString"),
                        currencyCode = obj.optString("countryCode"),
                        valueCents = obj.optLong("value", 0L),
                        message = obj.optString("message")
                    )
                )
            } else if (respType == "DeviceStatusResponse") {
                val st = obj.optString("stateAsString")
                out.add(
                    CashPollEvent(
                        type = "STATUS:$st",
                        currencyCode = "",
                        valueCents = 0L,
                        message = obj.optString("message")
                    )
                )
            }
        }
        out
    }

    suspend fun dispenseAmount(currencyCode: String, targetCents: Long): Boolean = execute {
        val dev = deviceId ?: return@execute false
        val body = JSONObject().apply {
            put("Value", targetCents)
            put("CountryCode", currencyCode)
        }.toString()
        val resp = postJson("/CashDevice/DispenseValue?deviceID=$dev", body)
        resp.first in 200..299
    }

    /**
     * Queries ITL Spectral Payout /CashDevice/GetAllLevels for real circulation box (max 80 mixed notes)
     * and denomination counts so local recycler inventory stays synced with hardware.
     */
    suspend fun getAllLevels(): Map<String, Int> = execute {
        val dev = deviceId ?: return@execute emptyMap()
        val resBody = get("/CashDevice/GetAllLevels?deviceID=$dev") ?: return@execute emptyMap()
        val arr = JSONArray(resBody)
        val levels = linkedMapOf<String, Int>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val country = obj.optString("countryCode")
            val value = obj.optLong("value", 0L)
            val stored = obj.optInt("storedInPayout", obj.optInt("level", 0))
            if (country.isNotBlank() && value > 0L) {
                levels["${country}_$value"] = stored
            }
        }
        levels
    }

    private fun probeInline(): Boolean {
        if (!authenticate()) return false
        val port = getConnectedUsbPorts().firstOrNull() ?: 0
        return openConnection(port)
    }

    private fun authenticate(): Boolean {
        val body = JSONObject().apply {
            put("Username", username)
            put("Password", password)
        }.toString()
        val req = Request.Builder()
            .url("$baseUrl/Users/Authenticate")
            .post(body.toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return false
            val text = resp.body?.string().orEmpty()
            bearerToken = try {
                val j = JSONObject(text)
                j.optString("token").ifEmpty { j.optString("jwtToken") }
            } catch (_: Exception) {
                text.trim().removeSurrounding("\"")
            }
            return !bearerToken.isNullOrBlank()
        }
    }

    private fun getConnectedUsbPorts(): List<Int> {
        val body = get("/CashDevice/GetConnectedUSBDevices") ?: return emptyList()
        return try {
            val arr = JSONArray(body)
            (0 until arr.length()).mapNotNull { i ->
                val s = arr.optString(i)
                Regex("\\d+").find(s)?.value?.toIntOrNull() ?: i
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun openConnection(comPortIndex: Int): Boolean {
        val payload = JSONObject().apply {
            put("ComPort", comPortIndex)
            put("SspAddress", 0)
            put("EnableAcceptor", false)
            put("EnableAutoAcceptEscrow", true)
            put("EnablePayout", true)
        }.toString()
        val (code, body) = postJson("/CashDevice/OpenConnection", payload)
        if (code !in 200..299) return false
        deviceId = try {
            JSONObject(body).optString("deviceID").ifEmpty { null }
        } catch (_: Exception) {
            null
        }
        return deviceId != null
    }

    private fun setDenominationInhibits(dev: String, denoms: List<String>, inhibit: Boolean) {
        val body = JSONObject().apply {
            put("ValueCountryCodes", JSONArray(denoms))
            put("Inhibit", inhibit)
        }.toString()
        postJson("/CashDevice/SetDenominationInhibits?deviceID=$dev", body)
    }

    private fun get(path: String): String? {
        val token = bearerToken ?: return null
        val req = Request.Builder()
            .url("$baseUrl$path")
            .addHeader("Authorization", "Bearer $token")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            return if (resp.isSuccessful) resp.body?.string() else null
        }
    }

    private fun postJson(path: String, json: String): Pair<Int, String> {
        val token = bearerToken ?: return 401 to ""
        val req = Request.Builder()
            .url("$baseUrl$path")
            .addHeader("Authorization", "Bearer $token")
            .post(json.toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            return resp.code to (resp.body?.string().orEmpty())
        }
    }

    private fun postNoBody(path: String): Int {
        val token = bearerToken ?: return 401
        val req = Request.Builder()
            .url("$baseUrl$path")
            .addHeader("Authorization", "Bearer $token")
            .post("".toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            .build()
        client.newCall(req).execute().use { resp ->
            return resp.code
        }
    }
}
