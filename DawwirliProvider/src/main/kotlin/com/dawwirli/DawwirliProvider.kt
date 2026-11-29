package com.dawwirli

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

class DawwirliProvider : MainAPI() {
    override var mainUrl = "https://premium.dawwirli.watch"
    override var name = "Dawwirli"
    override var lang = "ar"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    // data = معرّف|النوع|معرّف بديل (يُستخدم إن لم يرجع الأول أعمالاً)
    override val mainPage = mainPageOf(
        "home" to "الرئيسية",
        "b~437|movies|" to "أفضل ٥٠٠ فيلم عالميًّا",
        "mv-arabic|mixed|b~1448" to "أفلام عربية جديدة",
        "sr-arabic|mixed|1536" to "مسلسلات عربية تعرض الآن",
        "mv-foreign|mixed|913" to "أفلام أجنبية جديدة",
        "sr-foreign|mixed|1537" to "مسلسلات أجنبية تعرض الآن",
        "b~1435|movies|" to "أفلام تركية",
        "row6|series|1547" to "مسلسلات تركية مترجمة",
        "row7|series|b~1304" to "مسلسلات تركية مدبلجة",
        "row8|movies|b~428" to "أفلام أنمي",
        "row9|series|1552" to "مسلسلات أنمي",
        "b~1430|movies|" to "أفلام هندية",
        "row11|series|1548" to "مسلسلات آسيوية وكورية",
        "mv-cinema|mixed|a~906" to "بالسينما الآن"
    )

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun clean(n: String?): String {
        var s = (n ?: "").replace(Regex("\\[[^\\]]*\\]"), "")
            .replace(Regex("^\\s*[A-Z0-9][A-Z0-9-]{1,10}\\s*[-|:]\\s+"), "")
            .replace(Regex("\\s+-\\s*\\d{1,3}\\s*$"), "")
        repeat(3) {
            s = s.replace(Regex("\\s*\\((?:[A-Z]{2,3}|(?:19|20)\\d\\d)\\)\\s*$"), "")
                .replace(Regex("\\s*-\\s*(?:19|20)\\d\\d\\s*$"), "")
        }
        return s.trim()
    }

    private fun fixUrl2(u: String?): String? = when {
        u.isNullOrBlank() -> null
        u.startsWith("http") -> u
        u.startsWith("//") -> "https:$u"
        else -> mainUrl + (if (u.startsWith("/")) u else "/$u")
    }

    private suspend fun getJson(path: String): JSONObject? = try {
        val t = app.get(mainUrl + path, headers = mapOf("Accept" to "application/json")).text
        if (t.trimStart().startsWith("[")) JSONObject().put("items", JSONArray(t)) else JSONObject(t)
    } catch (e: Exception) {
        null
    }

    private fun JSONObject.toSearch(defaultKind: String = ""): SearchResponse? {
        val id = optString("id")
        if (id.isBlank()) return null
        val kind = optString("kind").ifBlank { optString("_kind") }.ifBlank { defaultKind }
        val title = clean(optString("name")).ifBlank { return null }
        val poster = fixUrl2(optString("poster").ifBlank { optString("cover") })
        val data = "${if (kind == "series") "series" else "movie"}|$id|${optString("ext")}"
        return if (kind == "series") {
            newTvSeriesSearchResponse(title, data, TvType.TvSeries) { posterUrl = poster }
        } else {
            newMovieSearchResponse(title, data, TvType.Movie) { posterUrl = poster }
        }
    }

    private fun JSONArray?.toSearchList(defaultKind: String = ""): List<SearchResponse> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { optJSONObject(it)?.toSearch(defaultKind) }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        // الصفحة الرئيسية: المميّز + الصفوف التي ليس لها صفحة «عرض الكل» مستقلة
        if (request.data == "home") {
            if (page > 1) return null
            val d = getJson("/api/ar/home") ?: return null
            val lists = ArrayList<HomePageList>()

            d.optJSONArray("hero").toSearchList().takeIf { it.isNotEmpty() }
                ?.let { lists.add(HomePageList("مميّز", it)) }

            val rows = d.optJSONArray("rows")
            if (rows != null) {
                for (i in 0 until rows.length()) {
                    val r = rows.optJSONObject(i) ?: continue
                    if (!r.isNull("catId")) continue
                    val items = r.optJSONArray("items").toSearchList()
                    if (items.isNotEmpty()) lists.add(HomePageList(r.optString("title", "..."), items))
                }
            }
            if (lists.isEmpty()) return null
            return newHomePageResponse(lists, hasNext = false)
        }

        // بقية الأقسام: صفحات /api/cat مع عرض المزيد
        val p = request.data.split("|")
        val id = p.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return null
        val kind = p.getOrNull(1).orEmpty().ifBlank { "mixed" }
        val alt = p.getOrNull(2).orEmpty()
        val defKind = when (kind) {
            "series" -> "series"
            "movies" -> "movie"
            else -> ""
        }

        var d = getJson("/api/cat?id=${enc(id)}&kind=${enc(kind)}&page=$page")
        var items = d?.optJSONArray("items")
        if ((items == null || items.length() == 0) && alt.isNotBlank()) {
            val altKind = if (kind == "series") "series" else "movies"
            d = getJson("/api/cat?id=${enc(alt)}&kind=${enc(altKind)}&page=$page")
            items = d?.optJSONArray("items")
        }
        val list = items.toSearchList(defKind)
        if (list.isEmpty()) return null
        val hasNext = (d?.optInt("pages", 0) ?: 0) > page
        return newHomePageResponse(listOf(HomePageList(request.name, list)), hasNext = hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val d = getJson("/api/search?q=${enc(query)}") ?: return emptyList()
        return d.optJSONArray("items").toSearchList()
    }

    override suspend fun load(url: String): LoadResponse? {
        val p = url.removePrefix(mainUrl).trimStart('/').split("|")
        val kind = p.getOrNull(0) ?: return null
        val id = p.getOrNull(1) ?: return null

        if (kind == "series") {
            val d = getJson("/api/series_info?series_id=${enc(id)}") ?: return null
            val info = d.optJSONObject("info") ?: JSONObject()
            val epsObj = d.optJSONObject("episodes") ?: JSONObject()

            val episodes = ArrayList<Episode>()
            val seasonKeys = epsObj.keys().asSequence().filter { it != "0" }
                .sortedBy { it.toIntOrNull() ?: 0 }.toList()
            for (sk in seasonKeys) {
                val arr = epsObj.optJSONArray(sk) ?: continue
                for (i in 0 until arr.length()) {
                    val e = arr.optJSONObject(i) ?: continue
                    val eid = e.optString("id")
                    if (eid.isBlank()) continue
                    val num = e.optString("episode_num").toIntOrNull()
                    val ext = e.optString("container_extension").ifBlank { "mkv" }
                    val rawTitle = e.optString("title").replace(Regex("^.*S\\d+E\\d+\\s*-?\\s*", RegexOption.IGNORE_CASE), "")
                    episodes.add(
                        newEpisode("series|$eid|$ext") {
                            this.name = clean(rawTitle).ifBlank { "الحلقة ${num ?: (i + 1)}" }
                            this.season = sk.toIntOrNull()
                            this.episode = num
                        }
                    )
                }
            }
            return newTvSeriesLoadResponse(clean(info.optString("name")), url, TvType.TvSeries, episodes) {
                posterUrl = fixUrl2(info.optString("cover"))
                backgroundPosterUrl = fixUrl2(Regex("https?://[^'\"\\]\\s,]+").find(info.optString("backdrop_path"))?.value)
                plot = info.optString("plot").ifBlank { null }
                year = info.optString("releaseDate").take(4).toIntOrNull()
                tags = info.optString("genre").split(",", "،", "/").map { it.trim() }.filter { it.isNotEmpty() }
            }
        }

        val d = getJson("/api/info?id=${enc(id)}") ?: return null
        val info = d.optJSONObject("info") ?: JSONObject()
        val md = d.optJSONObject("movie_data") ?: JSONObject()
        val ext = md.optString("container_extension").ifBlank { p.getOrNull(2).orEmpty().ifBlank { "mp4" } }
        val title = clean(md.optString("name").ifBlank { info.optString("name") })

        return newMovieLoadResponse(title, url, TvType.Movie, "movie|$id|$ext") {
            posterUrl = fixUrl2(info.optString("movie_image").ifBlank { info.optString("cover_big") })
            backgroundPosterUrl = fixUrl2(Regex("https?://[^'\"\\]\\s,]+").find(info.optString("backdrop_path"))?.value)
            plot = info.optString("plot").ifBlank { info.optString("description") }.ifBlank { null }
            year = info.optString("releasedate").take(4).toIntOrNull()
            tags = info.optString("genre").split(",", "،", "/").map { it.trim() }.filter { it.isNotEmpty() }
            duration = ((info.optString("duration_secs").toDoubleOrNull() ?: 0.0) / 60).toInt().takeIf { it > 0 }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val p = data.removePrefix(mainUrl).trimStart('/').split("|")
        val kind = p.getOrNull(0)?.takeIf { it == "series" || it == "movie" } ?: return false
        val id = p.getOrNull(1) ?: return false
        val ext = p.getOrNull(2).orEmpty().ifBlank { "mp4" }.lowercase()
        val isMp4 = ext == "mp4" || ext == "m4v"
        val q = "kind=$kind&id=${enc(id)}&ext=${enc(ext)}"

        suspend fun add(label: String, url: String, type: ExtractorLinkType) {
            callback(
                newExtractorLink(name, "$name • $label", url, type) {
                    this.referer = mainUrl
                    this.quality = Qualities.Unknown.value
                }
            )
        }

        // 1) نسخة mp4 بديلة جاهزة لنفس العمل (إن وُجدت)
        val alt = getJson("/api/altsource?$q")?.optJSONObject("alt")
        val altId = alt?.optString("id").orEmpty()
        if (alt != null && altId.isNotBlank()) {
            val altExt = alt.optString("ext").ifBlank { "mp4" }
            add("mp4 بديل", "$mainUrl/vod?kind=$kind&id=${enc(altId)}&ext=${enc(altExt)}", ExtractorLinkType.VIDEO)
        }

        // 2) الرابط المباشر (mp4) أو الملف الأصلي (غير mp4)
        if (isMp4) {
            add("mp4", "$mainUrl/vod?$q", ExtractorLinkType.VIDEO)
        } else {
            add("أصلي $ext", "$mainUrl/raw?$q", ExtractorLinkType.VIDEO)
        }

        // 3) بثّ HLS يحوّله الخادم
        add("HLS", "$mainUrl/hlsvod/${kind}_${id}_$ext/master.m3u8", ExtractorLinkType.M3U8)
        return true
    }
}
