package com.radium.inkwell.ui.sourcemanage

import com.radium.inkwell.core.source.SearchPage
import com.radium.inkwell.core.source.SearchResult
import com.radium.inkwell.core.source.SourceHttpClient.HttpStatusException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class ReadingSamplesTest {
    private fun book(id: String, title: String = "十日终焉", author: String = "作者") = SearchResult(
        title, "https://example.test/page/$id", author, sourceId = "fixture", variables = mapOf("id" to id),
    )

    @Test fun sameTitleUsesNextDistinctAddressWithItsOwnVariables() = runBlocking {
        val missing = book("1", author = "多人")
        val valid = book("2", author = "杀虫队队员")
        val page = SearchPage(listOf(book("0", "十日终焉番外"), missing, missing.copy(author = "重复"), valid, book("3")), true)
        val tried = mutableListOf<SearchResult>()
        val codes = mutableListOf<Int>()
        val id = page.tryReadingSamples("《十日终焉》", onMissing = { codes += it }) {
            tried += it
            if (it === missing) throw HttpStatusException(404, it.bookUrl)
            it.variables.getValue("id")
        }
        assertEquals("2", id)
        assertEquals(listOf(missing, valid), tried)
        assertEquals(listOf(404), codes)
    }

    @Test fun rewrittenQueryAndExactAuthorAreRankedBeforePartialMatches() = runBlocking {
        val byAuthor = book("2", "其他作品", "作者：杀虫队队员")
        val exact = book("3")
        val page = SearchPage(listOf(book("1", "十日终焉番外"), byAuthor, exact), false, "十日终焉")
        val tried = mutableListOf<SearchResult>()
        page.tryReadingSamples("杀虫队队员") {
            tried += it
            if (it == exact) throw HttpStatusException(410, it.bookUrl)
        }
        assertEquals(listOf(exact, byAuthor), tried)
    }

    @Test fun allMissingStopsAtThreeAndReportsLastFailure() = runBlocking {
        val page = SearchPage((1..10).map { book(it.toString()) }, false)
        val tried = mutableListOf<SearchResult>()
        val failure = assertFailsWith<HttpStatusException> {
            page.tryReadingSamples("无匹配") {
                tried += it
                throw HttpStatusException(if (tried.size == 3) 410 else 404, it.bookUrl)
            }
        }
        assertEquals(page.items.take(3), tried)
        assertEquals(410, failure.code)
    }

    @Test fun accessLimitsServerErrorsAndCancellationNeverSwitchBooks() = runBlocking {
        val page = SearchPage(listOf(book("1"), book("2")), false)
        val failures = listOf(401, 403, 429, 500).map { HttpStatusException(it, "https://example.test") } +
            listOf(CancellationException(), IllegalStateException("规则错误"))
        for (failure in failures) {
            var calls = 0
            val caught = assertFailsWith<Exception> {
                page.tryReadingSamples("十日终焉") {
                    calls++
                    throw failure
                }
            }
            assertSame(failure, caught)
            assertEquals(1, calls)
        }
    }

    @Test fun emptyPageDoesNotStartAProbe() = runBlocking {
        val error = assertFailsWith<IllegalStateException> {
            SearchPage(emptyList(), false).tryReadingSamples("测试") { error("不应发出请求") }
        }
        assertEquals("搜索无结果", error.message)
    }
}
