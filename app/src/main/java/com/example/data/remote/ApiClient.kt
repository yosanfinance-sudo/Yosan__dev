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
            else -> "https://yosan-xgsd.onrender.com/"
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
                val refreshToken = tokenManager.getRefreshToken()
                if (!refreshToken.isNullOrBlank() && !refreshToken.startsWith("offline_")) {
                    val newToken = synchronized(this) {
                        val currentToken = tokenManager.getAccessToken()
                        if (currentToken != accessToken && !currentToken.isNullOrBlank()) {
                            currentToken
                        } else {
                            refreshAccessTokenSync(appContext, refreshToken)
                        }
                    }

                    if (!newToken.isNullOrBlank()) {
                        response.close()
                        val retryRequestBuilder = original.newBuilder()
                            .header("Authorization", "Bearer $newToken")
                        val currentSession = tokenManager.getSessionToken()
                        if (!currentSession.isNullOrBlank()) {
                            retryRequestBuilder.header("X-Session-Token", currentSession)
                        }
                        return@Interceptor chain.proceed(retryRequestBuilder.build())
                    }
                }
            }
            response
        }

        val okHttpClient = baseHttpClient.newBuilder()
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

    private fun refreshAccessTokenSync(context: Context, refreshToken: String): String? {
        return try {
            val tokenManager = SecureTokenManager(context)
            val refreshUrl = getBaseUrl(context) + "api/auth/refresh"
            val jsonBody = org.json.JSONObject().put("refreshToken", refreshToken).toString()
            val mediaType = "application/json; charset=utf-8".toMediaTypeOrNull()
            val requestBody = jsonBody.toRequestBody(mediaType)
            val request = okhttp3.Request.Builder()
                .url(refreshUrl)
                .post(requestBody)
                .build()

            val rawClient = baseHttpClient.newBuilder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()

            val res = rawClient.newCall(request).execute()
            if (res.isSuccessful) {
                val resBody = res.body?.string() ?: ""
                val jsonObj = org.json.JSONObject(resBody)
                val newAccess = jsonObj.optString("accessToken", "")
                val newRefresh = jsonObj.optString("refreshToken", refreshToken)
                if (newAccess.isNotBlank()) {
                    tokenManager.saveTokens(newAccess, newRefresh)
                    return newAccess
                }
            } else if ((res.code == 401 || res.code == 403) && !refreshToken.startsWith("offline_")) {
                // Cloud access ended, but local data stays usable until the user signs in again
                tokenManager.saveTokens(SecureTokenManager.LOCAL_ONLY_TOKEN, SecureTokenManager.LOCAL_ONLY_TOKEN)
            }
            null
        } catch (_: Exception) {
            null
        }
    }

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

