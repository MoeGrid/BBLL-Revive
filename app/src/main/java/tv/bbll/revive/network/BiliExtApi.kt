package tv.bbll.revive.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

/**
 * Coroutine-based OkHttp API facade unifying all secondary endpoints that previously used
 * ad-hoc raw Threads and HttpURLConnection calls. Shares NetworkManager's OkHttpClient and CookieJar.
 */
class BiliExtApi(private val networkManager: NetworkManager) {

    data class ApiOpResult(val ok: Boolean, val message: String)

    data class CommentEntry(
        val rpid: Long,
        val author: String,
        val avatar: String,
        val level: Int,
        val isTop: Boolean,
        val ctime: Long,
        var likes: Int,
        var isLiked: Boolean = false,
        val message: String,
        val pictures: List<String>,
        val subReplies: List<Pair<String, String>>,
        val subReplyCount: Int
    )

    data class CommentPageResult(
        val ok: Boolean,
        val errorMessage: String = "",
        val totalCount: Int = 0,
        val totalPages: Int = 1,
        val entries: List<CommentEntry> = emptyList()
    )

    data class LiveHistoryDm(val uid: String, val timeline: String, val text: String)

    data class SubtitleCue(val fromMs: Long, val toMs: Long, val content: String)

    data class FollowerEntry(
        val mid: Long,
        val uname: String,
        val face: String,
        val sign: String,
        val attribute: Int,
        val mtime: Long,
        val level: Int = -1
    ) {
        val isMutualFollow: Boolean get() = attribute == 6
        val isFollowing: Boolean get() = attribute == 2 || attribute == 6
    }

    data class FollowersPageResult(
        val ok: Boolean,
        val errorMessage: String = "",
        val total: Int = 0,
        val hasMore: Boolean = false,
        val entries: List<FollowerEntry> = emptyList()
    )

    data class RecentDynamicUpEntry(
        val mid: Long,
        val uname: String,
        val face: String,
        val latestPubTime: Long
    )

    data class DynamicVideoFeedUpsResult(
        val ok: Boolean,
        val hasMore: Boolean = false,
        val offset: Long = 0L,
        val entries: List<RecentDynamicUpEntry> = emptyList()
    )

    data class UserCardInfo(
        val mid: Long,
        val name: String = "",
        val face: String = "",
        val sign: String = "",
        val level: Int = -1,
        val vipLabel: String = "",
        val following: Long = -1L,
        val follower: Long = -1L,
        val archiveCount: Int = -1
    )

    data class SpaceDynamicVideo(
        val bvid: String,
        val aid: Long,
        val title: String,
        val cover: String,
        val durationText: String,
        val playText: String,
        val danmakuText: String
    )

    data class SpaceDynamicEntry(
        val id: String,
        val type: String,
        val authorName: String,
        val pubTime: String,
        val pubAction: String,
        val text: String,
        val video: SpaceDynamicVideo? = null,
        val images: List<String> = emptyList(),
        val origAuthorName: String = "",
        val origSummary: String = "",
        val origVideo: SpaceDynamicVideo? = null,
        val origImages: List<String> = emptyList(),
        val commentId: Long = 0L,
        val commentType: Int = 17,
        var likeCount: Int = 0,
        var isLiked: Boolean = false,
        val commentCount: Int = 0,
        val forwardCount: Int = 0
    )

    data class SpaceDynamicPageResult(
        val ok: Boolean,
        val errorMessage: String = "",
        val hasMore: Boolean = false,
        val nextOffset: String = "",
        val entries: List<SpaceDynamicEntry> = emptyList()
    )

    data class CollectionEntry(
        val id: Long,
        val isSeason: Boolean, // true = 合集 (season), false = 系列 (series)
        val title: String,
        val cover: String,
        val description: String,
        val total: Int
    )

    data class CollectionsPageResult(
        val ok: Boolean,
        val errorMessage: String = "",
        val hasMore: Boolean = false,
        val entries: List<CollectionEntry> = emptyList()
    )

    data class CollectionVideoEntry(
        val bvid: String,
        val aid: Long,
        val title: String,
        val cover: String,
        val durationSec: Long,
        val viewCount: Long,
        val pubDate: Long
    )

    data class CollectionVideosPageResult(
        val ok: Boolean,
        val errorMessage: String = "",
        val total: Int = 0,
        val hasMore: Boolean = false,
        val entries: List<CollectionVideoEntry> = emptyList()
    )

    data class UserVideoEntry(
        val bvid: String,
        val aid: Long,
        val title: String,
        val cover: String,
        val author: String,
        val playCount: Long,
        val danmakuCount: Long,
        val durationText: String,
        val createdSec: Long
    )

    data class UserVideosPageResult(
        val ok: Boolean,
        val errorMessage: String = "",
        val total: Int = 0,
        val hasMore: Boolean = false,
        val entries: List<UserVideoEntry> = emptyList()
    )

    private val client get() = networkManager.httpClient

    suspend fun ensureBuvidCookies(): String = withContext(Dispatchers.IO) {
        val existing = networkManager.getCookieValue("buvid3")
        if (existing.isNotEmpty()) return@withContext existing
        try {
            val req = Request.Builder()
                .url("https://api.bilibili.com/x/frontend/finger/spi")
                .build()
            client.newCall(req).execute().use { resp ->
                val (b3, b4) = BiliExtParsers.parseBuvidFingerResponse(resp.body?.string().orEmpty())
                val toSave = mutableListOf<Cookie>()
                if (b3.isNotEmpty()) {
                    toSave += Cookie.Builder().name("buvid3").value(b3).domain("bilibili.com").path("/").build()
                }
                if (b4.isNotEmpty()) {
                    toSave += Cookie.Builder().name("buvid4").value(b4).domain("bilibili.com").path("/").build()
                }
                if (toSave.isNotEmpty()) {
                    networkManager.cookiePersistor.saveAll(toSave)
                    networkManager.loadCookie()
                }
                b3
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ""
        }
    }

    suspend fun fetchSearchSuggestions(term: String): List<String> = withContext(Dispatchers.IO) {
        try {
            val url = "https://s.search.bilibili.com/main/suggest".toHttpUrl().newBuilder()
                .addQueryParameter("term", term)
                .addQueryParameter("main_ver", "v1")
                .addQueryParameter("highlight", "")
                .build()
            val req = Request.Builder()
                .url(url)
                .header("Referer", "https://search.bilibili.com/")
                .build()
            client.newCall(req).execute().use { resp ->
                BiliExtParsers.parseSearchSuggestionsResponse(resp.body?.string().orEmpty())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun fetchLiveHistoryDanmaku(roomId: Long): List<LiveHistoryDm> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url("https://api.live.bilibili.com/xlive/web-room/v1/dM/gethistory?roomid=$roomId")
                .header("Referer", "https://live.bilibili.com/$roomId")
                .build()
            client.newCall(req).execute().use { resp ->
                BiliExtParsers.parseLiveHistoryDanmakuResponse(resp.body?.string().orEmpty())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun deleteHistory(kid: String): ApiOpResult = postCsrfForm(
        "https://api.bilibili.com/x/v2/history/delete",
        mapOf("kid" to kid)
    )

    suspend fun deleteFavorite(aid: Long, mediaId: Long): ApiOpResult = postCsrfForm(
        "https://api.bilibili.com/x/v3/fav/resource/batch-del",
        mapOf("resources" to "$aid:2", "media_id" to mediaId.toString())
    )

    suspend fun deleteLaterWatch(aid: Long): ApiOpResult = postCsrfForm(
        "https://api.bilibili.com/x/v2/history/toview/del",
        mapOf("aid" to aid.toString())
    )

    suspend fun toggleCommentLike(
        oid: Long,
        rpid: Long,
        like: Boolean,
        replyType: Int = 1
    ): ApiOpResult = postCsrfForm(
        "https://api.bilibili.com/x/v2/reply/action",
        mapOf(
            "type" to replyType.toString(),
            "oid" to oid.toString(),
            "rpid" to rpid.toString(),
            "action" to if (like) "1" else "0"
        )
    )

    suspend fun toggleDynamicLike(
        dynamicId: String,
        uid: Long,
        like: Boolean
    ): ApiOpResult = postCsrfForm(
        "https://api.vc.bilibili.com/dynamic_like/v1/dynamic_like/thumb",
        mapOf(
            "dynamic_id" to dynamicId,
            "up" to if (like) "1" else "2",
            "uid" to uid.toString()
        )
    )

    suspend fun fetchComments(
        oid: Long,
        sort: Int,
        page: Int,
        replyType: Int = 1
    ): CommentPageResult = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url("https://api.bilibili.com/x/v2/reply?type=$replyType&oid=$oid&sort=$sort&pn=$page&ps=20")
                .build()
            client.newCall(req).execute().use { resp ->
                BiliExtParsers.parseCommentsResponse(resp.body?.string().orEmpty(), page)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CommentPageResult(ok = false, errorMessage = "评论加载失败: ${e.message}")
        }
    }

    suspend fun fetchCommentThread(
        oid: Long,
        rootComment: CommentEntry,
        page: Int,
        replyType: Int = 1
    ): CommentPageResult = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url("https://api.bilibili.com/x/v2/reply/reply?type=$replyType&oid=$oid&root=${rootComment.rpid}&pn=$page&ps=20")
                .build()
            client.newCall(req).execute().use { resp ->
                BiliExtParsers.parseCommentThreadResponse(resp.body?.string().orEmpty(), rootComment, page)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CommentPageResult(ok = false, errorMessage = "楼中楼加载失败: ${e.message}")
        }
    }

    data class SegDanmakuFetchResult(
        val ok: Boolean,
        val elems: List<DanmakuSegDecoder.SegDanmakuElem> = emptyList()
    )

    /**
     * Fetches a 6-minute segment of protobuf danmaku from `x/v2/dm/web/seg.so` (with WBI signing)
     * and decodes it with the zero-dependency [DanmakuSegDecoder].
     * Distinguishes a valid (possibly empty) response from HTTP/network errors so callers can retry.
     */
    suspend fun fetchSegDanmakuResult(
        cid: Long,
        aid: Long,
        segmentIndex: Int
    ): SegDanmakuFetchResult = withContext(Dispatchers.IO) {
        try {
            val params = LinkedHashMap<String, String>()
            params["type"] = "1"
            params["oid"] = cid.toString()
            if (aid > 0L) params["pid"] = aid.toString()
            params["segment_index"] = segmentIndex.toString()
            val signed = networkManager.signWbiParams(params)
            val urlBuilder = "https://api.bilibili.com/x/v2/dm/web/seg.so".toHttpUrl().newBuilder()
            signed.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }
            val req = Request.Builder().url(urlBuilder.build()).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext SegDanmakuFetchResult(ok = false)
                }
                val bytes = resp.body?.bytes() ?: return@withContext SegDanmakuFetchResult(ok = true)
                SegDanmakuFetchResult(ok = true, elems = DanmakuSegDecoder.decode(bytes))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            SegDanmakuFetchResult(ok = false)
        }
    }

    /**
     * Fetches Bilibili CC / AI subtitle cues for a video via `x/player/wbi/v2`.
     */
    suspend fun fetchVideoSubtitles(
        aid: Long?,
        bvid: String?,
        cid: Long
    ): List<SubtitleCue> = withContext(Dispatchers.IO) {
        if (cid <= 0L) return@withContext emptyList()
        try {
            val params = LinkedHashMap<String, String>()
            if (aid != null && aid > 0L) params["aid"] = aid.toString()
            if (!bvid.isNullOrEmpty()) params["bvid"] = bvid
            params["cid"] = cid.toString()
            val signed = networkManager.signWbiParams(params)
            val urlBuilder = "https://api.bilibili.com/x/player/wbi/v2".toHttpUrl().newBuilder()
            signed.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }
            val req = Request.Builder().url(urlBuilder.build()).build()
            val subUrl = client.newCall(req).execute().use { resp ->
                BiliExtParsers.parseSubtitleListUrl(resp.body?.string().orEmpty())
            }
            if (subUrl.isEmpty()) return@withContext emptyList()
            val subReq = Request.Builder().url(subUrl).build()
            client.newCall(subReq).execute().use { resp ->
                BiliExtParsers.parseSubtitleCues(resp.body?.string().orEmpty())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Fetches a page of followers for [vmid] via `x/relation/followers`.
     */
    suspend fun fetchFollowers(
        vmid: Long,
        page: Int = 1,
        pageSize: Int = 20
    ): FollowersPageResult = withContext(Dispatchers.IO) {
        if (vmid <= 0L) {
            return@withContext FollowersPageResult(ok = false, errorMessage = "请先登录")
        }
        try {
            val url = "https://api.bilibili.com/x/relation/followers".toHttpUrl().newBuilder()
                .addQueryParameter("vmid", vmid.toString())
                .addQueryParameter("pn", page.coerceAtLeast(1).toString())
                .addQueryParameter("ps", pageSize.coerceIn(1, 50).toString())
                .addQueryParameter("order", "desc")
                .build()
            val req = Request.Builder()
                .url(url)
                .header("Referer", "https://space.bilibili.com/$vmid/fans/fans")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext FollowersPageResult(
                        ok = false,
                        errorMessage = "粉丝列表加载失败 (HTTP ${resp.code})"
                    )
                }
                val body = resp.body?.string().orEmpty()
                parseFollowersResponse(body, page.coerceAtLeast(1), pageSize.coerceIn(1, 50))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FollowersPageResult(ok = false, errorMessage = "粉丝列表加载失败: ${e.message ?: "网络异常"}")
        }
    }

    /**
     * Fetches a page of followed UPs for [vmid] via `x/relation/followings`.
     */
    suspend fun fetchFollowings(
        vmid: Long,
        page: Int = 1,
        pageSize: Int = 50
    ): FollowersPageResult = withContext(Dispatchers.IO) {
        if (vmid <= 0L) {
            return@withContext FollowersPageResult(ok = false, errorMessage = "请先登录")
        }
        try {
            val safePage = page.coerceAtLeast(1)
            val safeSize = pageSize.coerceIn(1, 50)
            val url = "https://api.bilibili.com/x/relation/followings".toHttpUrl().newBuilder()
                .addQueryParameter("vmid", vmid.toString())
                .addQueryParameter("pn", safePage.toString())
                .addQueryParameter("ps", safeSize.toString())
                .addQueryParameter("order", "desc")
                .build()
            val req = Request.Builder()
                .url(url)
                .header("Referer", "https://space.bilibili.com/$vmid/fans/follow")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext FollowersPageResult(
                        ok = false,
                        errorMessage = "关注列表加载失败 (HTTP ${resp.code})"
                    )
                }
                val body = resp.body?.string().orEmpty()
                parseFollowersResponse(body, safePage, safeSize)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FollowersPageResult(ok = false, errorMessage = "关注列表加载失败: ${e.message ?: "网络异常"}")
        }
    }

    /**
     * Fetches a page of chronological video dynamic uploads via
     * `x/polymer/web-dynamic/desktop/v1/feed/video` to determine each UP's latest upload time.
     */
    suspend fun fetchDynamicVideoFeedUps(
        page: Int = 1,
        offset: Long? = null
    ): DynamicVideoFeedUpsResult = withContext(Dispatchers.IO) {
        try {
            val safePage = page.coerceAtLeast(1)
            val urlBuilder = "https://api.bilibili.com/x/polymer/web-dynamic/desktop/v1/feed/video".toHttpUrl().newBuilder()
                .addQueryParameter("page", safePage.toString())
            if (offset != null && offset > 0L) {
                urlBuilder.addQueryParameter("offset", offset.toString())
            }
            val req = Request.Builder()
                .url(urlBuilder.build())
                .header("Referer", "https://t.bilibili.com/")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext DynamicVideoFeedUpsResult(ok = false)
                }
                parseDynamicVideoFeedUpsResponse(resp.body?.string().orEmpty())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            DynamicVideoFeedUpsResult(ok = false)
        }
    }

    /**
     * Fetches a user's current Bilibili level (`0..6`) via `x/web-interface/card`.
     * Returns `-1` if unavailable.
     */
    suspend fun fetchUserLevel(mid: Long): Int = fetchUserCard(mid)?.level ?: -1

    /**
     * Fetches a user's profile card (name, face, level, vip, following/follower counts)
     * via `x/web-interface/card`.
     */
    suspend fun fetchUserCard(mid: Long): UserCardInfo? = withContext(Dispatchers.IO) {
        if (mid <= 0L) return@withContext null
        try {
            val url = "https://api.bilibili.com/x/web-interface/card".toHttpUrl().newBuilder()
                .addQueryParameter("mid", mid.toString())
                .build()
            val req = Request.Builder()
                .url(url)
                .header("Referer", "https://space.bilibili.com/$mid")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                parseUserCard(resp.body?.string().orEmpty(), mid)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Fetches a user's full uploaded video list via WBI-signed `x/space/wbi/arc/search`,
     * supporting full historical pagination beyond `x/space/arc/list`'s recent cap.
     */
    suspend fun fetchUserVideos(
        mid: Long,
        page: Int = 1,
        pageSize: Int = 30
    ): UserVideosPageResult = withContext(Dispatchers.IO) {
        if (mid <= 0L) {
            return@withContext UserVideosPageResult(ok = false, errorMessage = "无效的用户 UID")
        }
        try {
            ensureBuvidCookies()
            val safePage = page.coerceAtLeast(1)
            val safePs = pageSize.coerceIn(1, 50)
            val params = LinkedHashMap<String, String>()
            params["mid"] = mid.toString()
            params["ps"] = safePs.toString()
            params["tid"] = "0"
            params["pn"] = safePage.toString()
            params["keyword"] = ""
            params["order"] = "pubdate"
            params["platform"] = "web"
            params["web_location"] = "1550101"
            params["order_avoided"] = "true"
            val signed = networkManager.signWbiParams(params)
            val urlBuilder = "https://api.bilibili.com/x/space/wbi/arc/search".toHttpUrl().newBuilder()
            signed.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }
            val req = Request.Builder()
                .url(urlBuilder.build())
                .header("Referer", "https://space.bilibili.com/$mid/video")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext UserVideosPageResult(
                        ok = false,
                        errorMessage = "投稿列表加载失败 (HTTP ${resp.code})"
                    )
                }
                parseUserVideosResponse(resp.body?.string().orEmpty(), safePage, safePs)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            UserVideosPageResult(ok = false, errorMessage = "投稿列表加载失败: ${e.message ?: "网络异常"}")
        }
    }

    /**
     * Fetches a user's space dynamics via `x/polymer/web-dynamic/v1/feed/space`.
     */
    suspend fun fetchUserSpaceDynamics(
        mid: Long,
        offset: String = ""
    ): SpaceDynamicPageResult = withContext(Dispatchers.IO) {
        if (mid <= 0L) {
            return@withContext SpaceDynamicPageResult(ok = false, errorMessage = "无效的用户 UID")
        }
        try {
            val params = LinkedHashMap<String, String>()
            params["host_mid"] = mid.toString()
            if (offset.isNotEmpty()) params["offset"] = offset
            params["timezone_offset"] = "-480"
            params["features"] = "itemOpusStyle"
            val signed = networkManager.signWbiParams(params)
            val urlBuilder = "https://api.bilibili.com/x/polymer/web-dynamic/v1/feed/space".toHttpUrl().newBuilder()
            signed.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }
            val req = Request.Builder()
                .url(urlBuilder.build())
                .header("Referer", "https://space.bilibili.com/$mid/dynamic")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext SpaceDynamicPageResult(
                        ok = false,
                        errorMessage = "动态加载失败 (HTTP ${resp.code})"
                    )
                }
                parseSpaceDynamicsResponse(resp.body?.string().orEmpty())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SpaceDynamicPageResult(ok = false, errorMessage = "动态加载失败: ${e.message ?: "网络异常"}")
        }
    }

    /**
     * Fetches a user's UGC collections (合集) and series (系列) via
     * `x/polymer/web-space/seasons_series_list`.
     */
    suspend fun fetchUserSeasonsAndSeries(
        mid: Long,
        page: Int = 1,
        pageSize: Int = 20
    ): CollectionsPageResult = withContext(Dispatchers.IO) {
        if (mid <= 0L) {
            return@withContext CollectionsPageResult(ok = false, errorMessage = "无效的用户 UID")
        }
        try {
            val url = "https://api.bilibili.com/x/polymer/web-space/seasons_series_list".toHttpUrl().newBuilder()
                .addQueryParameter("mid", mid.toString())
                .addQueryParameter("page_num", page.coerceAtLeast(1).toString())
                .addQueryParameter("page_size", pageSize.coerceIn(1, 20).toString())
                .build()
            val req = Request.Builder()
                .url(url)
                .header("Referer", "https://space.bilibili.com/$mid/channel/collectiondetail")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext CollectionsPageResult(
                        ok = false,
                        errorMessage = "合集与系列加载失败 (HTTP ${resp.code})"
                    )
                }
                parseSeasonsSeriesResponse(resp.body?.string().orEmpty(), page.coerceAtLeast(1), pageSize.coerceIn(1, 20))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CollectionsPageResult(ok = false, errorMessage = "合集与系列加载失败: ${e.message ?: "网络异常"}")
        }
    }

    /**
     * Fetches videos inside a specific UGC collection (合集) or series (系列).
     */
    suspend fun fetchCollectionVideos(
        mid: Long,
        collectionId: Long,
        isSeason: Boolean,
        page: Int = 1,
        pageSize: Int = 20
    ): CollectionVideosPageResult = withContext(Dispatchers.IO) {
        if (mid <= 0L || collectionId <= 0L) {
            return@withContext CollectionVideosPageResult(ok = false, errorMessage = "无效的合集参数")
        }
        try {
            val url = if (isSeason) {
                "https://api.bilibili.com/x/polymer/web-space/seasons_archives_list".toHttpUrl().newBuilder()
                    .addQueryParameter("mid", mid.toString())
                    .addQueryParameter("season_id", collectionId.toString())
                    .addQueryParameter("sort_reverse", "false")
                    .addQueryParameter("page_num", page.coerceAtLeast(1).toString())
                    .addQueryParameter("page_size", pageSize.coerceIn(1, 30).toString())
                    .build()
            } else {
                "https://api.bilibili.com/x/series/archives".toHttpUrl().newBuilder()
                    .addQueryParameter("mid", mid.toString())
                    .addQueryParameter("series_id", collectionId.toString())
                    .addQueryParameter("only_normal", "true")
                    .addQueryParameter("sort", "desc")
                    .addQueryParameter("pn", page.coerceAtLeast(1).toString())
                    .addQueryParameter("ps", pageSize.coerceIn(1, 30).toString())
                    .build()
            }
            val req = Request.Builder()
                .url(url)
                .header("Referer", "https://space.bilibili.com/$mid")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext CollectionVideosPageResult(
                        ok = false,
                        errorMessage = "合集视频加载失败 (HTTP ${resp.code})"
                    )
                }
                parseCollectionVideosResponse(resp.body?.string().orEmpty(), page.coerceAtLeast(1), pageSize.coerceIn(1, 30))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CollectionVideosPageResult(ok = false, errorMessage = "合集视频加载失败: ${e.message ?: "网络异常"}")
        }
    }

    private suspend fun postCsrfForm(url: String, fields: Map<String, String>): ApiOpResult =
        withContext(Dispatchers.IO) {
            val csrf = networkManager.getCsrfToken()
            if (csrf.isEmpty()) {
                return@withContext ApiOpResult(false, "请先登录")
            }
            try {
                val formBuilder = FormBody.Builder()
                fields.forEach { (k, v) -> formBuilder.add(k, v) }
                formBuilder.add("csrf", csrf)
                val req = Request.Builder()
                    .url(url)
                    .post(formBuilder.build())
                    .build()
                client.newCall(req).execute().use { resp ->
                    BiliExtParsers.parseCsrfOpResponse(resp.body?.string().orEmpty())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ApiOpResult(false, "操作失败: ${e.message ?: "网络异常"}")
            }
        }

    companion object {
        internal fun parseCommentsResponse(body: String, page: Int): CommentPageResult =
            BiliExtParsers.parseCommentsResponse(body, page)

        internal fun parseCommentThreadResponse(
            body: String,
            rootComment: CommentEntry,
            page: Int
        ): CommentPageResult = BiliExtParsers.parseCommentThreadResponse(body, rootComment, page)

        internal fun parseSubtitleListUrl(body: String): String =
            BiliExtParsers.parseSubtitleListUrl(body)

        internal fun parseSubtitleCues(body: String): List<SubtitleCue> =
            BiliExtParsers.parseSubtitleCues(body)

        internal fun parseFollowersResponse(body: String, page: Int, pageSize: Int): FollowersPageResult =
            BiliExtParsers.parseFollowersResponse(body, page, pageSize)

        internal fun parseUserCardLevel(body: String): Int =
            BiliExtParsers.parseUserCardLevel(body)

        internal fun parseUserCard(body: String, fallbackMid: Long): UserCardInfo? =
            BiliExtParsers.parseUserCard(body, fallbackMid)

        internal fun parseSpaceDynamicsResponse(body: String): SpaceDynamicPageResult =
            BiliExtParsers.parseSpaceDynamicsResponse(body)

        internal fun parseSeasonsSeriesResponse(body: String, page: Int, pageSize: Int): CollectionsPageResult =
            BiliExtParsers.parseSeasonsSeriesResponse(body, page, pageSize)

        internal fun parseCollectionVideosResponse(body: String, page: Int, pageSize: Int): CollectionVideosPageResult =
            BiliExtParsers.parseCollectionVideosResponse(body, page, pageSize)

        internal fun parseUserVideosResponse(body: String, page: Int, pageSize: Int): UserVideosPageResult =
            BiliExtParsers.parseUserVideosResponse(body, page, pageSize)

        internal fun parseDynamicVideoFeedUpsResponse(body: String): DynamicVideoFeedUpsResult =
            BiliExtParsers.parseDynamicVideoFeedUpsResponse(body)
    }
}
