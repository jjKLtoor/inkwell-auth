package com.radium.inkwell.ui.sourcemanage

import com.radium.inkwell.core.source.SearchPage
import com.radium.inkwell.core.source.SearchResult
import com.radium.inkwell.core.source.SourceHttpClient.HttpStatusException
import com.radium.inkwell.ui.search.SearchMatch
import com.radium.inkwell.ui.search.matchSearch
import com.radium.inkwell.ui.search.normalizeSearchMatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val MAX_READING_SAMPLES = 3

/** 同名书可能有多个版本。保留同分时的来源顺序和每条结果自己的变量，只按请求地址去重。 */
internal suspend fun <T> SearchPage.tryReadingSamples(
    keyword: String,
    onMissing: (Int) -> Unit = {},
    probe: suspend (SearchResult) -> T,
): T {
    val samples = withContext(Dispatchers.Default) {
        val query = normalizeSearchMatch(keyword)
        val rewritten = rewrittenKeyword?.let(::normalizeSearchMatch).orEmpty()
        // 校验时不对整页排序，也不复制可能很大的脚本变量表。
        val buckets = SearchMatch.entries.associateWith { linkedMapOf<String, SearchResult>() }
        for (hit in items) {
            val rank = minOf(hit.matchSearch(query), hit.matchSearch(rewritten))
            val bucket = buckets.getValue(rank)
            if (bucket.size < MAX_READING_SAMPLES) bucket.putIfAbsent(hit.bookUrl.trim(), hit)
            if (buckets.getValue(SearchMatch.EXACT_TITLE).size == MAX_READING_SAMPLES) break
        }
        buckets.values.asSequence().flatMap { it.values }
            .distinctBy { it.bookUrl.trim() }.take(MAX_READING_SAMPLES).toList()
    }
    for ((index, hit) in samples.withIndex()) {
        currentCoroutineContext().ensureActive()
        try {
            return probe(hit)
        } catch (e: HttpStatusException) {
            // 只跳过已失效的作品地址。登录、拒绝访问、限流和站点错误沿用原有处理。
            if ((e.code != 404 && e.code != 410) || index == samples.lastIndex) throw e
            onMissing(e.code)
        }
    }
    error("搜索无结果")
}
