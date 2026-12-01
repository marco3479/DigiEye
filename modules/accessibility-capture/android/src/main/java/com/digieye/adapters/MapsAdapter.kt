package com.digieye.adapters

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.text.Html
import android.util.Log
import androidx.core.content.ContextCompat
import com.digieye.core.PermissionHelper
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

class MapsAdapter(private val context: Context) {

    companion object {
        private const val TAG = "MapsAdapter"
        private const val DIRECTIONS_URL = "https://maps.googleapis.com/maps/api/directions/json"
        private const val NEARBY_URL = "https://maps.googleapis.com/maps/api/place/nearbysearch/json"
        private const val MAX_RESULTS = 5
        private const val LOCATION_REQUEST_KEY = "maps_location"
    }

    data class NearbyPlace(
        val name: String,
        val address: String,
        val latitude: Double,
        val longitude: Double,
        val distanceMeters: Int,
        val rating: Double?,
        val openNow: Boolean?
    )

    private data class DestinationTarget(
        val label: String,
        val apiDestination: String
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val fusedLocationClient = LocationServices.getFusedLocationProviderClient(context)
    private val geocoder = Geocoder(context, Locale.getDefault())
    private val permissionHelper = PermissionHelper(context)

    private var cachedNearbyResults: List<NearbyPlace> = emptyList()

    suspend fun getDirections(destination: String, mode: String?): String {
        val permissionMessage = ensureLocationPermissionMessage()
        if (permissionMessage != null) return permissionMessage

        val apiKey = getConfigValue("google_maps_api_key", "GOOGLE_MAPS_API_KEY")
            ?: return "Google Maps API key is missing. Add GOOGLE_MAPS_API_KEY to the app config first."
        val location = getCurrentDeviceLocation()
            ?: return "I couldn't determine your current location. Make sure location is enabled and permissions are granted."

        val resolvedMode = normalizeMode(mode)
        val target = resolveDestination(destination)
            ?: return "I couldn't resolve '$destination'. Say 'find nearby' first if you're referring to a numbered result."

        val url = DIRECTIONS_URL.toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("origin", "${location.latitude},${location.longitude}")
            ?.addQueryParameter("destination", target.apiDestination)
            ?.addQueryParameter("mode", resolvedMode)
            ?.addQueryParameter("key", apiKey)
            ?.build()
            ?: return "I couldn't build the directions request."

        return withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder().url(url).build()
                val response = client.newCall(request).execute()
                if (!response.isSuccessful) {
                    Log.e(TAG, "Directions API error: ${response.code}")
                    return@withContext "I couldn't get directions right now."
                }

                val body = response.body?.string().orEmpty()
                val json = JSONObject(body)
                val status = json.optString("status")
                if (status != "OK") {
                    return@withContext when (status) {
                        "ZERO_RESULTS" -> "I couldn't find a route to ${target.label}."
                        "NOT_FOUND" -> "I couldn't locate ${target.label}."
                        "REQUEST_DENIED" -> "Google Maps rejected the request. Check the API key configuration."
                        else -> "I couldn't get directions right now."
                    }
                }

                val route = json.getJSONArray("routes").getJSONObject(0)
                val leg = route.getJSONArray("legs").getJSONObject(0)
                val duration = leg.getJSONObject("duration").optString("text", "unknown time")
                val distance = leg.getJSONObject("distance").optString("text", "unknown distance")
                val steps = leg.getJSONArray("steps")

                val sb = StringBuilder()
                sb.append("Directions to ${target.label} by $resolvedMode. ")
                sb.append("Estimated time $duration, distance $distance. ")

                val visibleSteps = minOf(steps.length(), 8)
                for (i in 0 until visibleSteps) {
                    val step = steps.getJSONObject(i)
                    val instruction = htmlToText(step.optString("html_instructions"))
                    val stepDistance = step.optJSONObject("distance")?.optString("text").orEmpty()
                    sb.append("${i + 1}: $instruction")
                    if (stepDistance.isNotBlank()) {
                        sb.append(" for $stepDistance")
                    }
                    sb.append(". ")
                }

                if (steps.length() > visibleSteps) {
                    sb.append("There are ${steps.length() - visibleSteps} more steps after that.")
                }
                sb.toString()
            } catch (e: Exception) {
                Log.e(TAG, "Error getting directions", e)
                "I couldn't get directions right now."
            }
        }
    }

    suspend fun findNearby(category: String): String {
        val permissionMessage = ensureLocationPermissionMessage()
        if (permissionMessage != null) return permissionMessage

        val apiKey = getConfigValue("google_maps_api_key", "GOOGLE_MAPS_API_KEY")
            ?: return "Google Maps API key is missing. Add GOOGLE_MAPS_API_KEY to the app config first."
        val location = getCurrentDeviceLocation()
            ?: return "I couldn't determine your current location. Make sure location is enabled and permissions are granted."

        val url = NEARBY_URL.toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("location", "${location.latitude},${location.longitude}")
            ?.addQueryParameter("rankby", "distance")
            ?.addQueryParameter("keyword", category)
            ?.addQueryParameter("key", apiKey)
            ?.build()
            ?: return "I couldn't build the nearby search request."

        return withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder().url(url).build()
                val response = client.newCall(request).execute()
                if (!response.isSuccessful) {
                    Log.e(TAG, "Places API error: ${response.code}")
                    return@withContext "I couldn't search nearby places right now."
                }

                val body = response.body?.string().orEmpty()
                val json = JSONObject(body)
                val status = json.optString("status")
                if (status == "ZERO_RESULTS") {
                    cachedNearbyResults = emptyList()
                    return@withContext "I couldn't find any nearby $category."
                }
                if (status != "OK") {
                    return@withContext if (status == "REQUEST_DENIED") {
                        "Google Places rejected the request. Check the API key configuration."
                    } else {
                        "I couldn't search nearby places right now."
                    }
                }

                val results = json.getJSONArray("results")
                val places = mutableListOf<NearbyPlace>()
                for (i in 0 until minOf(results.length(), MAX_RESULTS)) {
                    val item = results.getJSONObject(i)
                    val geometry = item.getJSONObject("geometry").getJSONObject("location")
                    val placeLat = geometry.getDouble("lat")
                    val placeLng = geometry.getDouble("lng")
                    places.add(
                        NearbyPlace(
                            name = item.optString("name", "Unknown place"),
                            address = item.optString("vicinity", item.optString("formatted_address", "")),
                            latitude = placeLat,
                            longitude = placeLng,
                            distanceMeters = distanceBetween(location.latitude, location.longitude, placeLat, placeLng),
                            rating = item.optDouble("rating").takeIf { !it.isNaN() && it > 0.0 },
                            openNow = item.optJSONObject("opening_hours")?.let { opening ->
                                if (opening.has("open_now")) opening.optBoolean("open_now") else null
                            }
                        )
                    )
                }

                cachedNearbyResults = places
                if (places.isEmpty()) {
                    return@withContext "I couldn't find any nearby $category."
                }

                val sb = StringBuilder("Here are nearby $category results. ")
                places.forEachIndexed { index, place ->
                    sb.append("${index + 1}: ${place.name}")
                    if (place.address.isNotBlank()) sb.append(", ${place.address}")
                    sb.append(", ${formatDistance(place.distanceMeters)} away")
                    place.rating?.let { sb.append(", rated ${"%.1f".format(Locale.US, it)}") }
                    place.openNow?.let { sb.append(if (it) ", open now" else ", currently closed") }
                    sb.append(". ")
                }
                sb.append("You can say 'get directions to result 2' to reuse these results later.")
                sb.toString()
            } catch (e: Exception) {
                Log.e(TAG, "Error finding nearby places", e)
                "I couldn't search nearby places right now."
            }
        }
    }

    suspend fun getLocation(): String {
        val permissionMessage = ensureLocationPermissionMessage()
        if (permissionMessage != null) return permissionMessage

        val location = getCurrentDeviceLocation()
            ?: return "I couldn't determine your current location. Make sure location is enabled and permissions are granted."

        val address = withContext(Dispatchers.IO) {
            try {
                @Suppress("DEPRECATION")
                geocoder.getFromLocation(location.latitude, location.longitude, 1)?.firstOrNull()
            } catch (e: Exception) {
                Log.w(TAG, "Reverse geocoding failed", e)
                null
            }
        }

        if (address == null) {
            return "You're near latitude ${"%.5f".format(Locale.US, location.latitude)}, longitude ${"%.5f".format(Locale.US, location.longitude)}."
        }

        val street = listOfNotNull(address.subThoroughfare, address.thoroughfare)
            .joinToString(" ")
            .trim()
        val neighborhood = address.subLocality ?: address.locality ?: ""
        val city = address.locality ?: address.adminArea ?: ""

        val parts = listOf(street, neighborhood, city).filter { it.isNotBlank() }.distinct()
        return if (parts.isEmpty()) {
            "You're near latitude ${"%.5f".format(Locale.US, location.latitude)}, longitude ${"%.5f".format(Locale.US, location.longitude)}."
        } else {
            "You are at ${parts.joinToString(", ")}."
        }
    }

    fun getCachedNearbyResults(): List<NearbyPlace> = cachedNearbyResults

    private fun getConfigValue(prefKey: String, metaKey: String): String? {
        val prefs = context.getSharedPreferences("digieye_config", Context.MODE_PRIVATE)
        val fromPrefs = prefs.getString(prefKey, null)
        if (!fromPrefs.isNullOrBlank()) return fromPrefs

        return try {
            val appInfo = context.packageManager.getApplicationInfo(
                context.packageName,
                PackageManager.GET_META_DATA
            )
            appInfo.metaData?.getString(metaKey)?.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            null
        }
    }

    private fun normalizeMode(mode: String?): String {
        return when (mode?.trim()?.lowercase()) {
            null, "", "walk", "walking" -> "walking"
            "drive", "driving", "car" -> "driving"
            "transit", "bus", "train" -> "transit"
            else -> "walking"
        }
    }

    private fun resolveDestination(destination: String): DestinationTarget? {
        parseCachedResultIndex(destination)?.let { index ->
            val place = cachedNearbyResults.getOrNull(index - 1) ?: return null
            return DestinationTarget(
                label = place.name,
                apiDestination = "${place.latitude},${place.longitude}"
            )
        }

        val cleaned = destination.trim()
        if (cleaned.isBlank()) return null
        return DestinationTarget(label = cleaned, apiDestination = cleaned)
    }

    private fun parseCachedResultIndex(destination: String): Int? {
        val match = Regex("(result|place)\\s+(\\d+)", RegexOption.IGNORE_CASE).find(destination)
        return match?.groupValues?.getOrNull(2)?.toIntOrNull()
    }

    private suspend fun getCurrentDeviceLocation(): Location? {
        if (!hasLocationPermission()) return null

        return withContext(Dispatchers.IO) {
            try {
                Tasks.await(fusedLocationClient.lastLocation)?.let { return@withContext it }
            } catch (e: Exception) {
                Log.w(TAG, "lastLocation failed", e)
            }

            try {
                val tokenSource = CancellationTokenSource()
                Tasks.await(
                    fusedLocationClient.getCurrentLocation(
                        Priority.PRIORITY_BALANCED_POWER_ACCURACY,
                        tokenSource.token
                    )
                )
            } catch (e: Exception) {
                Log.e(TAG, "getCurrentLocation failed", e)
                null
            }
        }
    }

    private fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    private fun ensureLocationPermissionMessage(): String? {
        val status = permissionHelper.checkAndRequestPermissions(
            permissions = listOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ),
            explanation = "DigiEye needs location permission to use maps. The system will ask you now.",
            requestKey = LOCATION_REQUEST_KEY
        )
        return permissionHelper.buildStatusMessage(
            status = status,
            requestedMessage = "DigiEye needs location permission to do that. The system should ask you now.",
            deniedMessage = "I need location permission to do that. You can enable it in Settings."
        )
    }

    private fun distanceBetween(
        startLat: Double,
        startLng: Double,
        endLat: Double,
        endLng: Double
    ): Int {
        val results = FloatArray(1)
        Location.distanceBetween(startLat, startLng, endLat, endLng, results)
        return results[0].toInt()
    }

    private fun formatDistance(distanceMeters: Int): String {
        return if (distanceMeters < 1000) {
            "$distanceMeters meters"
        } else {
            "${"%.1f".format(Locale.US, distanceMeters / 1000.0)} kilometers"
        }
    }

    private fun htmlToText(html: String): String {
        return Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY)
            .toString()
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
