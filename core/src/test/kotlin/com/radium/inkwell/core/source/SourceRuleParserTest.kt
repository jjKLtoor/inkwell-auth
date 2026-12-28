package com.radium.inkwell.core.source

import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.source.SourceRuleParser.Target
import com.radium.inkwell.core.source.js.RhinoScriptRuntime
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SourceRuleParserTest {
    private val source = BookSourceRule(
        bookSourceUrl = "https://fixture.example",
        searchUrl = "/search?q={{key}}",
        ruleSearch = SearchRuleSet(bookList = "books", name = "title", bookUrl = "link", author = "$.by"),
        ruleBookInfo = BookInfoRuleSet(name = "title"),
        ruleToc = TocRuleSet(chapterList = "chapters", chapterName = "title", chapterUrl = "link"),
        ruleContent = ContentRuleSet(content = "body"),
    )
    private val requests = mutableListOf<String>()

    private fun engine(vararg parsers: SourceRuleParser, status: Int = 200, body: (String) -> String): BookSourceEngine {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val path = chain.request().url.encodedPath
            requests += path
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(status).message("Fixture").body(body(path).toResponseBody()).build()
        }.build()
        return BookSourceEngine(SourceHttpClient(client), scriptRuntime = RhinoScriptRuntime(), ruleParsers = parsers.toList())
    }

    @Test fun independentParserUsesExistingModelsAndSharesDetailPageWithToc() = runBlocking {
        val extension = SourceRuleParser { id, target, rule ->
            if (id != source.id) null else when (target) {
                Target.LIST -> RuleNode.JsonPath("$.data.$rule")
                Target.FIELD -> when (rule) {
                    "title" -> RuleNode.Fallback(listOf(RuleNode.JsonPath("$.title"), RuleNode.JsonPath("$.label")))
                    "link" -> RuleNode.JsonPath("$.href")
                    "body" -> RuleNode.Js("'<p>' + JSON.parse(result).text + '</p>'")
                    else -> null
                }
            }
        }
        val engine = engine(extension) { path ->
            when (path) {
                "/search" -> """{"data":{"books":[{"label":"新格式","href":"/book","by":"作者"},{"label":"缺地址"}]}}"""
                "/book" -> """{"title":"书名","data":{"chapters":[{"label":"第一章","href":"/chapter"}]}}"""
                "/chapter" -> """{"text":"正文"}"""
                else -> error(path)
            }
        }
        val hit = engine.search(source, "新格式").items.single()
        assertEquals("新格式", hit.title)
        assertEquals("作者", hit.author)
        val detail = engine.getDetail(source, hit.bookUrl, variables = hit.variables)
        assertEquals("书名", detail.title)
        val chapter = engine.getToc(source, detail.tocUrl, bookUrl = hit.bookUrl, variables = detail.variables).single()
        assertEquals("第一章", chapter.title)
        val content = engine.getContent(source, chapter.url, chapterVariable = chapter.variable, variables = detail.variables)
        assertEquals("正文", content.elements.filterIsInstance<ContentElement.Paragraph>().single().text)
        assertEquals(listOf("/search", "/book", "/chapter"), requests)
    }

    @Test fun firstMatchWinsAndDoesNotChangeOtherSources() = runBlocking {
        val first = SourceRuleParser { id, target, rule ->
            if (id == source.id && target == Target.FIELD && rule == "title") RuleNode.Literal("扩展") else null
        }
        val second = SourceRuleParser { _, _, rule -> if (rule == "title") RuleNode.JsonPath("$.label") else null }
        val engine = engine(first, second) { """{"books":[{"label":"普通","link":"/book"}]}""" }
        assertEquals("扩展", engine.search(source, "关键词").items.single().title)
        assertEquals("普通", engine.search(source.copy(bookSourceUrl = "https://other.example"), "关键词").items.single().title)
        assertEquals(2, requests.size)
    }

    @Test fun preparedNativeRulesKeepPrecedence() = runBlocking {
        val prepared = BookSourceRule(
            bookSourceUrl = source.id,
            ruleToc = TocRuleSet("a.chapter", "text", "href"),
            ruleContent = ContentRuleSet("main@html"),
        ).also { it.prepareNativeRules() }
        assertTrue(prepared.usesNativeRules)
        val engine = engine(SourceRuleParser { _, _, _ -> error("原生规则不应重复解析") }) {
            """<a class="chapter" href="/chapter">原生章节</a>"""
        }
        assertEquals("原生章节", engine.getToc(prepared, prepared.baseUrl + "/toc").single().title)
        assertEquals(listOf("/toc"), requests)
    }

    @Test fun parserFailureDoesNotRetryOrFallThrough() = runBlocking {
        val failure = SourceRuleParser { _, _, _ -> throw SourceException("规则格式错误") }
        val engine = engine(failure, SourceRuleParser { _, _, _ -> error("不应重试") }) { "{}" }
        assertEquals("规则格式错误", assertFailsWith<SourceException> { engine.search(source, "测试") }.message)
        assertEquals(listOf("/search"), requests)
    }

    @Test fun httpFailureStopsBeforeParsing() = runBlocking {
        for ((status, attempts) in listOf(500 to 1, 403 to 3)) {
            requests.clear()
            val engine = engine(SourceRuleParser { _, _, _ -> error("不应解析") }, status = status) { "error" }
            assertEquals(status, assertFailsWith<SourceHttpClient.HttpStatusException> { engine.search(source, "测试") }.code)
            // 来源客户端对 403 有两次退避重试，解析器不能再发请求。
            assertEquals(List(attempts) { "/search" }, requests)
        }
    }

    @Test fun emptyListAndMissingContentKeepBusinessSemantics() = runBlocking {
        val engine = engine { """{"books":[],"chapters":[]}""" }
        assertTrue(engine.search(source, "测试").items.isEmpty())
        assertFailsWith<SourceException> { engine.getToc(source, source.baseUrl + "/toc") }
        assertFailsWith<SourceException> { engine.getContent(source, source.baseUrl + "/chapter") }
        assertEquals(listOf("/search", "/toc", "/chapter"), requests)
    }
}
