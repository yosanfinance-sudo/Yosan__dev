package com.example.data.remote

import android.content.Context
import android.os.Build
import com.example.BuildConfig
import com.example.utils.SecureTokenManager
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.concurrent.TimeUnit

object ApiClient {

    private const val PREFS_NAME = "api_client_prefs"
    private const val KEY_CUSTOM_URL = "custom_backend_url"

    fun getBaseUrl(context: Context? = null): String {
        if (context != null) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val custom = prefs.getString(KEY_CUSTOM_URL, null)
            if (!custom.isNullOrBlank()) {
                val clean = custom.trim()
                // Section 12: Enforce HTTPS for remote internet URLs; permit cleartext only on local loopback / LAN developer testing IPs
                val isPrivateOrLocal = clean.startsWith("http://localhost") ||
                        clean.startsWith("http://127.") ||
                        clean.startsWith("http://10.") ||
                        clean.startsWith("http://192.168.") ||
                        clean.matches(Regex("^http://172\\.(1[6-9]|2[0-9]|3[0-1])\\..*"))

                if (clean.startsWith("https://") || isPrivateOrLocal) {
                    return if (clean.endsWith("/")) clean else "$clean/"
                }
            }
        }

        val defaultOnlineUrl = try {
            com.example.BuildConfig.DEFAULT_BACKEND_URL.trim()
        } catch (_: Exception) {
            ""
        }

        // Section 11: Avoid hardcoded third-party production URL
        return when {
            defaultOnlineUrl.isNotBlank() -> if (defaultOnlineUrl.endsWith("/")) defaultOnlineUrl else "$defaultOnlineUrl/"
            else -> "https://yosan-dev.onrender.com/"
        }
    }

    @Synchronized
    fun setCustomBaseUrl(context: Context, url: String?) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (url.isNullOrBlank()) {
            prefs.edit().remove(KEY_CUSTOM_URL).apply()
        } else {
            prefs.edit().putString(KEY_CUSTOM_URL, url.trim()).apply()
        }
        authApi = null
    }

    /** Longer than the server's 100 s wait for the AI provider, so the server's clear error arrives first. */
    private const val AGENT_READ_TIMEOUT_SECONDS = 130

    /** Shared dispatcher, connection pool and thread pool; derive variants with [OkHttpClient.newBuilder]. */
    private val baseHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(60, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    private val moshi: Moshi by lazy {
        Moshi.Builder()
            .addLast(KotlinJsonAdapterFactory())
            .build()
    }

    @Volatile
    private var authApi: AuthApi? = null

    @Synchronized
    fun getAuthApi(context: Context): AuthApi {
        authApi?.let { return it }
        val appContext = context.applicationContext
        val tokenManager = SecureTokenManager(appContext)

        // Section 10: Redact sensitive tokens and headers in debug logging
        val logging = HttpLoggingInterceptor().apply {
            level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.HEADERS else HttpLoggingInterceptor.Level.NONE
            redactHeader("Authorization")
            redactHeader("X-Session-Token")
        }

        val authInterceptor = Interceptor { chain ->
            val original = chain.request()
            val accessToken = tokenManager.getAccessToken()
            val sessionToken = tokenManager.getSessionToken()

            val requestBuilder = original.newBuilder()
            if (SecureTokenManager.isServerToken(accessToken)) {
                requestBuilder.header("Authorization", "Bearer $accessToken")
            }
            if (!sessionToken.isNullOrBlank()) {
                requestBuilder.header("X-Session-Token", sessionToken)
            }
            val response = chain.proceed(requestBuilder.build())

            // Automatic Session Refresh on HTTP 401 Unauthorized
            if (response.code == 401 && !original.url.encodedPath.contains("/auth/refresh") && !original.url.encodedPath.contains("/auth/google")) {
                val usedRefreshToken = tokenManager.getRefreshToken()
                val outcome = refreshSession(appContext, usedRefreshToken)
                if (outcome is RefreshOutcome.Refreshed) {
                    response.close()
                    val retryRequestBuilder = original.newBuilder()
                        .header("Authorization", "Bearer ${outcome.accessToken}")
                    val currentSession = tokenManager.getSessionToken()
                    if (!currentSession.isNullOrBlank()) {
                        retryRequestBuilder.header("X-Session-Token", currentSession)
                    }
                    return@Interceptor chain.proceed(retryRequestBuilder.build())
                }
            }
            response
        }

        // A Yosan AI turn waits for the AI provider, which can take well over a minute
        val agentTimeoutInterceptor = Interceptor { chain ->
            if (chain.request().url.encodedPath.endsWith("/api/agent")) {
                chain.withReadTimeout(AGENT_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS).proceed(chain.request())
            } else {
                chain.proceed(chain.request())
            }
        }

        val okHttpClient = baseHttpClient.newBuilder()
            .addInterceptor(agentTimeoutInterceptor)
            .addInterceptor(authInterceptor)
            .addInterceptor(logging)
            .build()

        return Retrofit.Builder()
            .baseUrl(getBaseUrl(appContext))
            .client(okHttpClient)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(AuthApi::class.java)
            .also { authApi = it }
    }

    /**
     * Sends a non-blocking background request to the health endpoint to wake up
     * the backend if it is asleep (e.g. Render free tier cold start).
     */
    fun prewarmBackend(context: Context? = null) {
        try {
            val url = getBaseUrl(context) + "api/health"
            val request = okhttp3.Request.Builder()
                .url(url)
                .get()
                .build()

            baseHttpClient.newCall(request).enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                    // Silent fail: best effort wake-up ping
                }

                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    response.close()
                }
            })
        } catch (_: Exception) {
            // Best effort ignore
        }
    }

    /** Result of one attempt to renew the server session. */
    sealed class RefreshOutcome {
        data class Refreshed(val accessToken: String) : RefreshOutcome()
        /** The server refused the refresh token (expired, revoked or reused); local data stays usable. */
        object Rejected : RefreshOutcome()
        /** No answer from the server (offline, timeout, 5xx): keep the session and try later. */
        object Unavailable : RefreshOutcome()
        /** This device has no server session to refresh (local-only sign-in). */
        object NoSession : RefreshOutcome()
    }

    // Refresh tokens are single use on the server: two refreshes with the same token would end the session
    private val refreshLock = Any()

    /**
     * Renews the server session, one caller at a time. [usedRefreshToken] is the token the caller saw;
     * if another caller has already rotated it, the newer access token is returned instead of refreshing again.
     */
    fun refreshSession(context: Context, usedRefreshToken: String? = null): RefreshOutcome = synchronized(refreshLock) {
        val appContext = context.applicationContext
        val tokenManager = SecureTokenManager(appContext)
        val refreshToken = tokenManager.getRefreshToken()
        if (!SecureTokenManager.isServerToken(refreshToken)) return@synchronized RefreshOutcome.NoSession
        if (usedRefreshToken != null && usedRefreshToken != refreshToken) {
            val current = tokenManager.getAccessToken()
            if (SecureTokenManager.isServerToken(current)) return@synchronized RefreshOutcome.Refreshed(current!!)
        }
        try {
            val refreshUrl = getBaseUrl(appContext) + "api/auth/refresh"
            val jsonBody = org.json.JSONObject().put("refreshToken", refreshToken).toString()
            val requestBody = jsonBody.toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull())
            val request = okhttp3.Request.Builder()
                .url(refreshUrl)
                .post(requestBody)
                .build()

            val rawClient = baseHttpClient.newBuilder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()

            rawClient.newCall(request).execute().use { res ->
                when {
                    res.isSuccessful -> {
                        val jsonObj = org.json.JSONObject(res.body?.string() ?: "")
                        val newAccess = jsonObj.optString("accessToken", "")
                        val newRefresh = jsonObj.optString("refreshToken", "")
                        val expiresIn = jsonObj.optLong("expiresIn", DEFAULT_ACCESS_TTL_SECONDS)
                        if (newAccess.isNotBlank() && newRefresh.isNotBlank()) {
                            tokenManager.saveTokens(newAccess, newRefresh, expiresIn)
                            RefreshOutcome.Refreshed(newAccess)
                        } else {
                            RefreshOutcome.Unavailable
                        }
                    }
                    res.code == 401 || res.code == 403 -> {
                        // Server access ended, but local data stays usable until the user signs in again
                        tokenManager.saveTokens(SecureTokenManager.LOCAL_ONLY_TOKEN, SecureTokenManager.LOCAL_ONLY_TOKEN)
                        RefreshOutcome.Rejected
                    }
                    else -> RefreshOutcome.Unavailable
                }
            }
        } catch (_: Exception) {
            RefreshOutcome.Unavailable
        }
    }

    const val DEFAULT_ACCESS_TTL_SECONDS = 900L

    @Volatile
    private var googleDriveApi: GoogleDriveApi? = null

    @Synchronized
    fun getGoogleDriveApi(): GoogleDriveApi {
        googleDriveApi?.let { return it }
        val logging = HttpLoggingInterceptor().apply {
            level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.HEADERS else HttpLoggingInterceptor.Level.NONE
            redactHeader("Authorization")
        }
        val client = baseHttpClient.newBuilder()
            .addInterceptor(logging)
            .build()

        return Retrofit.Builder()
            .baseUrl("https://www.googleapis.com/")
            .client(client)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(GoogleDriveApi::class.java)
            .also { googleDriveApi = it }
    }
}

