package com.bently.weatherpulse

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private val activityJob = Job()
    private val uiScope = CoroutineScope(Dispatchers.Main + activityJob)

    private lateinit var etCity: EditText
    private lateinit var btnSearch: Button
    private lateinit var btnRefresh: Button
    private lateinit var btnLocation: Button
    private lateinit var progressBar: ProgressBar
    private lateinit var tvLocation: TextView
    private lateinit var tvTemperature: TextView
    private lateinit var tvCondition: TextView
    private lateinit var tvHumidity: TextView
    private lateinit var tvWind: TextView
    private lateinit var tvFeelsLike: TextView
    private lateinit var tvUpdated: TextView
    private lateinit var hourlyForecastContainer: LinearLayout
    private lateinit var dailyForecastContainer: LinearLayout

    private var lastSearchedCity = "Kikuyu"
    private var lastCoordinates: Pair<Double, Double>? = null

    private val locationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissions ->
            val granted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true
            if (granted) {
                fetchCurrentGpsWeather()
            } else {
                Toast.makeText(this, "Location permission denied", Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etCity = findViewById(R.id.etCity)
        btnSearch = findViewById(R.id.btnSearch)
        btnRefresh = findViewById(R.id.btnRefresh)
        btnLocation = findViewById(R.id.btnLocation)
        progressBar = findViewById(R.id.progressBar)
        tvLocation = findViewById(R.id.tvLocation)
        tvTemperature = findViewById(R.id.tvTemperature)
        tvCondition = findViewById(R.id.tvCondition)
        tvHumidity = findViewById(R.id.tvHumidity)
        tvWind = findViewById(R.id.tvWind)
        tvFeelsLike = findViewById(R.id.tvFeelsLike)
        tvUpdated = findViewById(R.id.tvUpdated)
        hourlyForecastContainer = findViewById(R.id.hourlyForecastContainer)
        dailyForecastContainer = findViewById(R.id.dailyForecastContainer)

        btnSearch.setOnClickListener {
            val query = etCity.text.toString().trim()
            if (query.isNotEmpty()) {
                lastSearchedCity = query
                lastCoordinates = null
                fetchWeatherForCity(query)
            } else {
                Toast.makeText(this, "Enter a city name", Toast.LENGTH_SHORT).show()
            }
        }

        btnRefresh.setOnClickListener {
            val coords = lastCoordinates
            if (coords != null) {
                fetchWeatherForCoordinates(coords.first, coords.second)
            } else {
                val currentInput = etCity.text.toString().trim()
                val targetCity = currentInput.ifEmpty { lastSearchedCity }
                fetchWeatherForCity(targetCity)
            }
        }

        btnLocation.setOnClickListener {
            checkLocationPermissionAndFetch()
        }

        etCity.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                btnSearch.performClick()
                true
            } else {
                false
            }
        }

        fetchWeatherForCity(lastSearchedCity)
    }

    private fun checkLocationPermissionAndFetch() {
        val fineGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarseGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (fineGranted || coarseGranted) {
            fetchCurrentGpsWeather()
        } else {
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun fetchCurrentGpsWeather() {
        val locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val gpsEnabled = locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
        val networkEnabled = locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)

        if (!gpsEnabled && !networkEnabled) {
            Toast.makeText(this, "Turn on Location / GPS on your phone", Toast.LENGTH_LONG).show()
            return
        }

        setLoading(true)
        val provider = if (networkEnabled) LocationManager.NETWORK_PROVIDER else LocationManager.GPS_PROVIDER

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            locationManager.getCurrentLocation(
                provider,
                CancellationSignal(),
                ContextCompat.getMainExecutor(this)
            ) { location ->
                val resolved = location ?: getBestLastKnownLocation(locationManager)
                if (resolved != null) {
                    lastCoordinates = Pair(resolved.latitude, resolved.longitude)
                    fetchWeatherForCoordinates(resolved.latitude, resolved.longitude)
                } else {
                    setLoading(false)
                    Toast.makeText(this, "Unable to detect GPS coordinates", Toast.LENGTH_LONG).show()
                }
            }
        } else {
            val resolved = getBestLastKnownLocation(locationManager)
            if (resolved != null) {
                lastCoordinates = Pair(resolved.latitude, resolved.longitude)
                fetchWeatherForCoordinates(resolved.latitude, resolved.longitude)
            } else {
                setLoading(false)
                Toast.makeText(this, "No cached GPS fix available", Toast.LENGTH_LONG).show()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun getBestLastKnownLocation(locationManager: LocationManager): Location? {
        val providers = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER
        )
        return providers.mapNotNull { provider ->
            try {
                locationManager.getLastKnownLocation(provider)
            } catch (_: Exception) {
                null
            }
        }.maxByOrNull { it.time }
    }

    private fun fetchWeatherForCity(cityQuery: String) {
        setLoading(true)

        uiScope.launch {
            try {
                val weatherData = withContext(Dispatchers.IO) {
                    val encodedCity = URLEncoder.encode(cityQuery, "UTF-8")
                    val geoUrl =
                        "https://geocoding-api.open-meteo.com/v1/search?name=$encodedCity&count=1&language=en&format=json"
                    val geoJson = JSONObject(httpGet(geoUrl))
                    val results = geoJson.optJSONArray("results")
                        ?: throw Exception("City \"$cityQuery\" not found")

                    if (results.length() == 0) {
                        throw Exception("City \"$cityQuery\" not found")
                    }

                    val place = results.getJSONObject(0)
                    val name = place.getString("name")
                    val country = place.optString("country", "")
                    val lat = place.getDouble("latitude")
                    val lon = place.getDouble("longitude")
                    val label = if (country.isNotEmpty()) "$name, $country" else name

                    loadForecastByCoords(lat, lon, label)
                }

                applyWeatherToUi(weatherData)
            } catch (e: Exception) {
                Toast.makeText(
                    this@MainActivity,
                    e.message ?: "Failed to load weather",
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                setLoading(false)
            }
        }
    }

    private fun fetchWeatherForCoordinates(lat: Double, lon: Double) {
        setLoading(true)

        uiScope.launch {
            try {
                val weatherData = withContext(Dispatchers.IO) {
                    val label = resolvePlaceName(lat, lon)
                    loadForecastByCoords(lat, lon, label)
                }

                etCity.setText(weatherData.displayName.substringBefore(","))
                applyWeatherToUi(weatherData)
            } catch (e: Exception) {
                Toast.makeText(
                    this@MainActivity,
                    e.message ?: "Failed to load GPS weather",
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                setLoading(false)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolvePlaceName(lat: Double, lon: Double): String {
        return try {
            val geocoder = Geocoder(this, Locale.getDefault())
            val addresses = geocoder.getFromLocation(lat, lon, 1)
            val addr = addresses?.firstOrNull()
            val locality = addr?.locality ?: addr?.subAdminArea ?: addr?.adminArea
            val country = addr?.countryName
            when {
                !locality.isNullOrBlank() && !country.isNullOrBlank() -> "$locality, $country"
                !locality.isNullOrBlank() -> locality
                else -> String.format(Locale.US, "GPS (%.3f, %.3f)", lat, lon)
            }
        } catch (_: Exception) {
            String.format(Locale.US, "GPS (%.3f, %.3f)", lat, lon)
        }
    }

    private fun loadForecastByCoords(lat: Double, lon: Double, displayName: String): WeatherResult {
        val forecastUrl =
            "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,relative_humidity_2m,apparent_temperature,weather_code,wind_speed_10m" +
                "&hourly=temperature_2m,weather_code,precipitation_probability" +
                "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
                "&timezone=auto"
        val forecastJson = JSONObject(httpGet(forecastUrl))
        val current = forecastJson.getJSONObject("current")
        val currentTime = current.getString("time")

        // Parse next 24 hours starting from the current hour prefix (yyyy-MM-ddTHH)
        val hourly = forecastJson.getJSONObject("hourly")
        val hourlyTimes = hourly.getJSONArray("time")
        val hourlyTemps = hourly.getJSONArray("temperature_2m")
        val hourlyCodes = hourly.getJSONArray("weather_code")
        val hourlyRain = hourly.getJSONArray("precipitation_probability")

        val currentHourPrefix = currentTime.take(13)
        var startIndex = 0
        for (i in 0 until hourlyTimes.length()) {
            if (hourlyTimes.getString(i).startsWith(currentHourPrefix)) {
                startIndex = i
                break
            }
        }

        val hourlyList = mutableListOf<HourlyForecast>()
        val endIndex = minOf(startIndex + 24, hourlyTimes.length())
        for (i in startIndex until endIndex) {
            hourlyList.add(
                HourlyForecast(
                    time = hourlyTimes.getString(i),
                    temperature = hourlyTemps.getDouble(i),
                    weatherCode = hourlyCodes.getInt(i),
                    rainProbability = hourlyRain.optInt(i, 0)
                )
            )
        }

        // Parse 7-day daily forecast
        val daily = forecastJson.getJSONObject("daily")
        val dates = daily.getJSONArray("time")
        val codes = daily.getJSONArray("weather_code")
        val maxTemps = daily.getJSONArray("temperature_2m_max")
        val minTemps = daily.getJSONArray("temperature_2m_min")
        val rainProbs = daily.getJSONArray("precipitation_probability_max")

        val forecastList = mutableListOf<DailyForecast>()
        for (i in 0 until dates.length()) {
            forecastList.add(
                DailyForecast(
                    date = dates.getString(i),
                    weatherCode = codes.getInt(i),
                    maxTemp = maxTemps.getDouble(i),
                    minTemp = minTemps.getDouble(i),
                    rainProbability = rainProbs.optInt(i, 0)
                )
            )
        }

        return WeatherResult(
            displayName = displayName,
            temperature = current.getDouble("temperature_2m"),
            apparentTemp = current.getDouble("apparent_temperature"),
            humidity = current.getInt("relative_humidity_2m"),
            windSpeed = current.getDouble("wind_speed_10m"),
            weatherCode = current.getInt("weather_code"),
            time = currentTime,
            hourlyForecasts = hourlyList,
            dailyForecasts = forecastList
        )
    }

    private fun applyWeatherToUi(weatherData: WeatherResult) {
        tvLocation.text = weatherData.displayName
        tvTemperature.text = "${weatherData.temperature}°C"
        tvCondition.text = describeWmoCode(weatherData.weatherCode)
        tvHumidity.text = "${weatherData.humidity}%"
        tvWind.text = "${weatherData.windSpeed} km/h"
        tvFeelsLike.text = "${weatherData.apparentTemp}°C"
        tvUpdated.text = "Observation time: ${weatherData.time.replace("T", " ")}"
        renderHourlyForecasts(weatherData.hourlyForecasts)
        renderDailyForecasts(weatherData.dailyForecasts)
    }

    private fun setLoading(loading: Boolean) {
        progressBar.visibility = if (loading) View.VISIBLE else View.GONE
        btnSearch.isEnabled = !loading
        btnRefresh.isEnabled = !loading
        btnLocation.isEnabled = !loading
    }

    private fun renderHourlyForecasts(hours: List<HourlyForecast>) {
        hourlyForecastContainer.removeAllViews()

        hours.forEachIndexed { index, hour ->
            val cardBackground = GradientDrawable().apply {
                setColor(Color.parseColor("#0F172A"))
                cornerRadius = 32f
                setStroke(2, Color.parseColor(if (index == 0) "#38BDF8" else "#334155"))
            }

            val itemLayout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                background = cardBackground
                setPadding(28, 22, 28, 22)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = if (index < hours.lastIndex) 16 else 0
                }
            }

            val tvHourLabel = TextView(this).apply {
                text = if (index == 0) "Now" else hour.time.substringAfter("T")
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
            }

            val tvHourTemp = TextView(this).apply {
                text = "${hour.temperature.toInt()}°C"
                setTextColor(Color.parseColor("#F8FAFC"))
                textSize = 17f
                setTypeface(null, Typeface.BOLD)
                setPadding(0, 10, 0, 6)
            }

            val tvHourCond = TextView(this).apply {
                text = describeWmoCode(hour.weatherCode)
                setTextColor(Color.parseColor("#CBD5E1"))
                textSize = 12f
            }

            val tvHourRain = TextView(this).apply {
                text = "${hour.rainProbability}% rain"
                setTextColor(Color.parseColor("#38BDF8"))
                textSize = 11f
                setPadding(0, 6, 0, 0)
            }

            itemLayout.addView(tvHourLabel)
            itemLayout.addView(tvHourTemp)
            itemLayout.addView(tvHourCond)
            itemLayout.addView(tvHourRain)
            hourlyForecastContainer.addView(itemLayout)
        }
    }

    private fun renderDailyForecasts(days: List<DailyForecast>) {
        dailyForecastContainer.removeAllViews()
        val parser = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val formatter = SimpleDateFormat("EEE, MMM d", Locale.US)

        days.forEachIndexed { index, day ->
            val label = when (index) {
                0 -> "Today"
                1 -> "Tomorrow"
                else -> try {
                    val parsed = parser.parse(day.date)
                    if (parsed != null) formatter.format(parsed) else day.date
                } catch (_: Exception) {
                    day.date
                }
            }

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 14, 0, 14)
            }

            val tvDay = TextView(this).apply {
                text = label
                setTextColor(Color.parseColor("#F8FAFC"))
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f)
            }

            val tvSummary = TextView(this).apply {
                text = "${describeWmoCode(day.weatherCode)} • ${day.rainProbability}% rain"
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 13f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.8f)
            }

            val tvRange = TextView(this).apply {
                text = "${day.minTemp.toInt()}° / ${day.maxTemp.toInt()}°"
                setTextColor(Color.parseColor("#38BDF8"))
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f)
            }

            row.addView(tvDay)
            row.addView(tvSummary)
            row.addView(tvRange)
            dailyForecastContainer.addView(row)

            if (index < days.lastIndex) {
                val divider = View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        1
                    )
                    setBackgroundColor(Color.parseColor("#334155"))
                }
                dailyForecastContainer.addView(divider)
            }
        }
    }

    private fun httpGet(urlString: String): String {
        val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10000
            readTimeout = 10000
        }
        return try {
            val code = connection.responseCode
            if (code !in 200..299) {
                throw Exception("Server error ($code)")
            }
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun describeWmoCode(code: Int): String = when (code) {
        0 -> "Clear sky"
        1 -> "Mainly clear"
        2 -> "Partly cloudy"
        3 -> "Overcast"
        45, 48 -> "Foggy"
        51, 53, 55 -> "Drizzle"
        61, 63, 65 -> "Rain"
        66, 67 -> "Freezing rain"
        71, 73, 75 -> "Snowfall"
        80, 81, 82 -> "Rain showers"
        95 -> "Thunderstorm"
        96, 99 -> "Thunderstorm + hail"
        else -> "Code $code"
    }

    override fun onDestroy() {
        super.onDestroy()
        activityJob.cancel()
    }

    private data class HourlyForecast(
        val time: String,
        val temperature: Double,
        val weatherCode: Int,
        val rainProbability: Int
    )

    private data class DailyForecast(
        val date: String,
        val weatherCode: Int,
        val maxTemp: Double,
        val minTemp: Double,
        val rainProbability: Int
    )

    private data class WeatherResult(
        val displayName: String,
        val temperature: Double,
        val apparentTemp: Double,
        val humidity: Int,
        val windSpeed: Double,
        val weatherCode: Int,
        val time: String,
        val hourlyForecasts: List<HourlyForecast>,
        val dailyForecasts: List<DailyForecast>
    )
}