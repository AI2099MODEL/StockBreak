package com.example

import android.content.Context
import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.Body
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import java.util.concurrent.TimeUnit

@JsonClass(generateAdapter = true)
data class GeminiRequest(
    val contents: List<GeminiContent>
)

@JsonClass(generateAdapter = true)
data class GeminiContent(
    val parts: List<GeminiPart>
)

@JsonClass(generateAdapter = true)
data class GeminiPart(
    val text: String
)

@JsonClass(generateAdapter = true)
data class GeminiResponse(
    val candidates: List<GeminiCandidate>?
)

@JsonClass(generateAdapter = true)
data class GeminiCandidate(
    val content: GeminiContent?
)

interface GeminiApiService {
    @POST("v1beta/models/{model}:generateContent")
    suspend fun generateContent(
        @Path("model") model: String,
        @Query("key") apiKey: String,
        @Body request: GeminiRequest
    ): GeminiResponse
}

object GeminiApiHelper {
    private val candidateModels = listOf("gemini-2.5-flash", "gemini-3.5-flash", "gemini-flash-latest")

    suspend fun generateContentWithFallback(apiKey: String, request: GeminiRequest): GeminiResponse {
        var lastException: Exception? = null
        for (model in candidateModels) {
            try {
                val response = GeminiRetrofit.service.generateContent(model, apiKey, request)
                if (response.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text?.isNotBlank() == true) {
                    return response
                }
            } catch (e: Exception) {
                lastException = e
            }
        }
        throw lastException ?: Exception("Gemini API request failed across models")
    }
}

object GeminiRetrofit {
    private val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(60, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    val service: GeminiApiService by lazy {
        Retrofit.Builder()
            .baseUrl("https://generativelanguage.googleapis.com/")
            .client(okHttpClient)
            .addConverterFactory(MoshiConverterFactory.create())
            .build()
            .create(GeminiApiService::class.java)
    }
}

data class AiAnalysisResult(
    val recommendation: String, // neutral trend tag: UPTREND, DOWNTREND, SIDEWAYS
    val confidenceScore: Int, // 0-100
    val keyPoints: List<String>,
    val technicalPoints: List<String>,
    val fundamentalPoints: List<String>,
    val riskPoints: List<String>,
    val tradePlan: String,
    val rawMarkdown: String
)

object UserKeyManager {
    private const val PREFS_NAME = "app_user_prefs"
    private const val KEY_GEMINI_API = "user_gemini_api_key"

    fun getGeminiApiKey(context: Context? = null): String {
        val ctx = context ?: try { MyApplication.instance } catch (e: Exception) { null }
        if (ctx != null) {
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val customKey = prefs.getString(KEY_GEMINI_API, "")?.trim().orEmpty()
            if (customKey.isNotBlank()) return customKey
        }
        return BuildConfig.GEMINI_API_KEY
    }

    fun getCustomKey(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_GEMINI_API, "")?.trim().orEmpty()
    }

    fun saveGeminiApiKey(context: Context, key: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_GEMINI_API, key.trim()).apply()
    }

    fun clearGeminiApiKey(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove(KEY_GEMINI_API).apply()
    }

    fun hasCustomKey(context: Context): Boolean {
        return getCustomKey(context).isNotBlank()
    }
}

object GeminiStockAnalyzer {
    private fun trendLabel(changePct: Double): String = when {
        changePct >= 0.5 -> "UPTREND"
        changePct <= -0.5 -> "DOWNTREND"
        else -> "SIDEWAYS"
    }

    suspend fun analyzeStockWithAi(
        symbol: String,
        companyName: String,
        currentPrice: Double,
        changePercent: Double,
        scanResult: ScanResult?
    ): AiAnalysisResult = withContext(Dispatchers.IO) {
        val apiKey = UserKeyManager.getGeminiApiKey()
        
        val effectivePrice = when {
            currentPrice > 0.0 -> currentPrice
            scanResult?.price != null && scanResult.price > 0.0 -> scanResult.price
            else -> 1000.0
        }
        val effectiveChangePct = when {
            currentPrice > 0.0 -> changePercent
            scanResult != null -> scanResult.changePercent
            else -> 0.0
        }

        val techScore = scanResult?.score ?: 5
        val techStrategies = scanResult?.strategies ?: "Price Action & Volume Analysis"
        val techReasons = scanResult?.reasons ?: "Consolidation near moving averages"

        // Fetch real-time live internet news for this stock from web feeds
        val liveArticles = try {
            NewsTickerService.fetchNewsForQuery("$companyName $symbol stock market news")
        } catch (e: Exception) {
            emptyList()
        }
        val liveNewsContext = if (liveArticles.isNotEmpty()) {
            liveArticles.take(5).joinToString("\n") { "• ${it.title} [Source: ${it.source}, Time: ${it.timeAgo}]" }
        } else {
            "No recent online breaking articles found. Utilizing latest real-time market quote data."
        }

        val prompt = """
            You are a neutral market-information assistant for Indian (NSE/BSE) stocks. The app is NOT SEBI registered.
            STRICT RULES: Do NOT give buy, sell, hold, accumulate or exit calls. Do NOT give price targets, stop losses,
            entry/exit levels, position sizes or any personalised investment advice. Only describe facts: price movement,
            indicator readings, company news and known risks.

            Summarise publicly available information for:
            - Ticker: $symbol
            - Company Name: $companyName
            - Current Price (CMP): ₹${"%.2f".format(effectivePrice)} (${"%.2f".format(effectiveChangePct)}%)
            - Active Indicators: $techStrategies

            --- REAL-TIME LIVE INTERNET NEWS & WEB GROUNDING DATA (FETCHED LIVE) ---
            $liveNewsContext
            --- END LIVE INTERNET CONTEXT ---

            IMPORTANT: Output your entire analysis in BULLET POINTS ONLY under the following 4 headers:

            ### KEY HIGHLIGHTS
            - Bullet point 1
            - Bullet point 2
            - Bullet point 3

            ### TECHNICAL ANALYSIS
            - Bullet point 1
            - Bullet point 2
            - Bullet point 3

            ### FUNDAMENTAL DRIVERS
            - Bullet point 1
            - Bullet point 2
            - Bullet point 3

            ### RISK FACTORS
            - Bullet point 1
            - Bullet point 2
        """.trimIndent()

        try {
            val request = GeminiRequest(
                contents = listOf(
                    GeminiContent(
                        parts = listOf(GeminiPart(text = prompt))
                    )
                )
            )

            val response = GeminiApiHelper.generateContentWithFallback(apiKey, request)
            val responseText = response.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text
                ?: "Unable to retrieve AI analysis at this moment."

            // Neutral price-trend tag from today's move (facts only, no buy/sell call).
            val rec = trendLabel(effectiveChangePct)
            val confidence = 0

            val keyPoints = extractBullets(responseText, "KEY HIGHLIGHTS", "RECOMMENDATION", "VERDICT")
            val techPoints = extractBullets(responseText, "TECHNICAL ANALYSIS", "TECHNICAL")
            val fundPoints = extractBullets(responseText, "FUNDAMENTAL DRIVERS", "FUNDAMENTAL")
            val riskPoints = extractBullets(responseText, "RISK FACTORS", "RISK")

            AiAnalysisResult(
                recommendation = rec,
                confidenceScore = confidence,
                keyPoints = if (keyPoints.isNotEmpty()) keyPoints else listOf(
                    "Current Market Price (CMP) is ₹${"%.2f".format(effectivePrice)} (${"%.2f".format(effectiveChangePct)}% today).",
                    "Indicators active: $techStrategies."
                ),
                technicalPoints = if (techPoints.isNotEmpty()) techPoints else listOf(
                    "Price action indicates consolidation near key support zones.",
                    "Indicators active: $techStrategies.",
                    "Technical reason: $techReasons."
                ),
                fundamentalPoints = if (fundPoints.isNotEmpty()) fundPoints else listOf(
                    "Key constituent in its industry with solid market capitalization.",
                    "Favorable macro-economic and sector tailwinds in India."
                ),
                riskPoints = if (riskPoints.isNotEmpty()) riskPoints else listOf(
                    "Broad market volatility and overall index fluctuations.",
                    "Past price movement does not indicate future results."
                ),
                tradePlan = "",
                rawMarkdown = responseText
            )
        } catch (e: Exception) {
            AiAnalysisResult(
                recommendation = trendLabel(effectiveChangePct),
                confidenceScore = 0,
                keyPoints = listOf(
                    "CMP: ₹${"%.2f".format(effectivePrice)} (${"%.2f".format(effectiveChangePct)}%).",
                    "Strategy: $techStrategies."
                ),
                technicalPoints = listOf(
                    "Indicator notes: $techReasons."
                ),
                fundamentalPoints = listOf(
                    "Leading market participant with liquid trading volumes."
                ),
                riskPoints = listOf(
                    "Broad market volatility and overall index fluctuations."
                ),
                tradePlan = "",
                rawMarkdown = "Analysis for $symbol"
            )
        }
    }

    private fun extractBullets(text: String, vararg keywords: String): List<String> {
        val lines = text.lines()
        val bullets = mutableListOf<String>()
        var capturing = false
        for (line in lines) {
            val trimmed = line.trim()
            val isHeader = trimmed.startsWith("#") || (trimmed.startsWith("**") && trimmed.endsWith("**"))
            if (isHeader) {
                if (capturing && bullets.isNotEmpty()) break
                if (keywords.any { trimmed.contains(it, ignoreCase = true) }) {
                    capturing = true
                    continue
                }
            }
            if (capturing && (trimmed.startsWith("-") || trimmed.startsWith("*") || trimmed.startsWith("•") || trimmed.firstOrNull()?.isDigit() == true)) {
                val cleaned = trimmed.replace(Regex("^[\\-*•\\d\\.\\s]+"), "").trim()
                if (cleaned.isNotBlank()) {
                    bullets.add(cleaned)
                }
            }
        }
        return bullets
    }
}

@JsonClass(generateAdapter = true)
data class StockInfoJson(
    val symbol: String,
    val name: String
)

object GeminiStockAutocompleter {
    suspend fun fetchAiSuggestions(query: String): List<StockInfoJson> = withContext(Dispatchers.IO) {
        val apiKey = UserKeyManager.getGeminiApiKey()
        val prompt = """
            You are an AI stock market search autocomplete assistant for Indian (NSE/BSE) and global stock markets.
            The user typed: "$query".

            Identify up to 6 real companies or stock tickers matching or closely related to "$query".
            For Indian equities, ensure symbols end with ".NS" (e.g., TATAMOTORS.NS, RELIANCE.NS, MOTHERSON.NS, IRFC.NS, ZOMATO.NS).
            For US or Global equities, use standard ticker symbols (e.g., AAPL, TSLA, NVDA).

            OUTPUT ONLY valid raw JSON array of objects without markdown formatting or surrounding text.
            Each object format:
            {"symbol": "TICKER", "name": "Company Name"}
        """.trimIndent()

        try {
            val request = GeminiRequest(
                contents = listOf(
                    GeminiContent(
                        parts = listOf(GeminiPart(text = prompt))
                    )
                )
            )

            val response = GeminiApiHelper.generateContentWithFallback(apiKey, request)
            val responseText = response.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text ?: return@withContext emptyList()

            val jsonString = responseText
                .replace("```json", "")
                .replace("```", "")
                .trim()

            val listType = com.squareup.moshi.Types.newParameterizedType(List::class.java, StockInfoJson::class.java)
            val moshi = com.squareup.moshi.Moshi.Builder().build()
            val adapter = moshi.adapter<List<StockInfoJson>>(listType)
            adapter.fromJson(jsonString) ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }
}

object GeminiMarketChatAssistant {
    suspend fun askMarketAi(userQuery: String): String = withContext(Dispatchers.IO) {
        val apiKey = UserKeyManager.getGeminiApiKey()
        
        // Fetch live internet news matching the query
        val liveArticles = try {
            NewsTickerService.fetchNewsForQuery(userQuery)
        } catch (e: Exception) {
            emptyList()
        }

        val liveContext = if (liveArticles.isNotEmpty()) {
            liveArticles.take(6).joinToString("\n") { "• ${it.title} [Source: ${it.source}, Time: ${it.timeAgo}]" }
        } else {
            val general = NewsTickerService.fetchLatestNews()
            general.take(6).joinToString("\n") { "• $it" }
        }

        val nowStr = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date())

        val prompt = """
            You are a neutral market-news assistant connected to live Google News feeds. The app is NOT SEBI registered.
            Never give buy/sell/hold calls, price targets, stop losses, entry/exit levels or personalised investment advice.
            If asked for a recommendation, politely explain you can only share information and suggest consulting a SEBI-registered adviser.
            
            Current Date & Time: $nowStr
            
            USER QUESTION: "$userQuery"

            REAL-TIME LIVE INTERNET NEWS & WEB GROUNDING CONTEXT (FETCHED LIVE RIGHT NOW):
            $liveContext

            INSTRUCTIONS:
            1. Provide an accurate, highly relevant, and concise explanation answering the user's question.
            2. Incorporate the live internet web context provided above to discuss recent developments, news drivers, or market sentiment.
            3. Use bullet points and short bold headings for readability.
            4. Emphasize that your insight incorporates real-time live internet market updates.
        """.trimIndent()

        try {
            val request = GeminiRequest(
                contents = listOf(
                    GeminiContent(
                        parts = listOf(GeminiPart(text = prompt))
                    )
                )
            )

            val response = GeminiApiHelper.generateContentWithFallback(apiKey, request)
            response.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text
                ?: "Unable to retrieve live market intelligence at this moment. Please check network connectivity."
        } catch (e: Exception) {
            "Network error connecting to live AI market service: ${e.message}"
        }
    }
}


