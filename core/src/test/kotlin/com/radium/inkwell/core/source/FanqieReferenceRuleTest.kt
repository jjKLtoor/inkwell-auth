package com.radium.inkwell.core.source

import com.radium.inkwell.core.source.js.RhinoScriptRuntime
import com.radium.inkwell.core.source.js.ScriptRuntime
import com.radium.inkwell.core.source.js.ScriptValue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 使用本轮核验的公开规则，所有响应均在拦截器内构造。 */
class FanqieReferenceRuleTest {
    private fun reference(): BookSourceRule {
        val file = System.getenv("INKWELL_AUTH_SNAPSHOT")
        assumeTrue(file != null)
        val row = Json.parseToJsonElement(File(requireNotNull(file)).readText()).jsonArray.single {
            it.jsonObject["bookSourceGroup"]?.jsonPrimitive?.content?.contains("大厂正版") == true &&
                it.jsonObject["bookSourceName"]?.jsonPrimitive?.content?.contains("番茄") == true
        }
        return BookSourceRule.fromJson(row.toString()).also {
            assertEquals(null, PortableSourceImport.convert(row.jsonObject, it))
            it.prepareNativeRules()
            assertTrue(!it.usesNativeRules)
        }
    }

    @Test fun 番茄参考规则无需网页登录即可发起搜索() = runBlocking {
        val source = reference()
        val hosts = mutableListOf<String>()
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            hosts += request.url.host
            assertTrue(request.header("Cookie").isNullOrEmpty())
            assertTrue(request.header("Authorization").isNullOrEmpty())
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body("""{"data":{"ret_data":[{"title":"公开测试书","author":"作者","book_id":"1234567890123456789"}]}}""".toResponseBody())
                .build()
        }.build()
        val engine = BookSourceEngine(SourceHttpClient(transport), scriptRuntime = RhinoScriptRuntime())
        assertEquals("公开测试书", engine.search(source, "公开测试书").items.single().title)
        assertEquals(listOf("api.fanqiesdk.com"), hosts)
    }

    @Test fun 番茄空搜索只尝试规则指定的两个不同入口() = runBlocking {
        val source = reference()
        val routes = mutableListOf<String?>()
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            routes += chain.request().url.queryParameter("aid")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body("""{"data":{"ret_data":[]}}""".toResponseBody()).build()
        }.build()
        val engine = BookSourceEngine(SourceHttpClient(transport), scriptRuntime = RhinoScriptRuntime())
        assertTrue(engine.search(source, "空搜索").items.isEmpty())
        // 规则会在首个响应为空时切换 aid。两次请求应命中不同入口，不能重放同一请求。
        assertEquals(2, routes.size)
        assertEquals(2, routes.filterNotNull().distinct().size)
    }

    @Test fun 番茄参考规则的详情与目录可在现有脚本沙箱执行() = runBlocking {
        val source = reference()
        val issues = mutableListOf<String>()
        val runtime = RhinoScriptRuntime()
        val traced = object : ScriptRuntime by runtime {
            override fun eval(script: String, bindings: Map<String, Any?>, jsLib: String?): String? =
                record { runtime.eval(script, bindings, jsLib) }

            override fun evalForList(script: String, bindings: Map<String, Any?>, jsLib: String?): ScriptValue =
                record { runtime.evalForList(script, bindings, jsLib) }

            private fun <T> record(run: () -> T): T = try {
                run()
            } catch (error: Exception) {
                val method = Regex("""(?:method|property|function|read|call)\s+['"]?([a-zA-Z][a-zA-Z0-9_]*)""")
                    .find(error.message.orEmpty())?.groupValues?.get(1)
                // 只取 Rhino 的错误摘要，丢弃脚本正文、地址与合成请求参数。
                val summary = error.message.orEmpty().substringBefore(" (source-")
                    .substringBefore(" (rule")
                    .replace(Regex("""https?://[^\s'"]+"""), "[地址]")
                    .replace(Regex("[A-Za-z0-9_-]{24,}"), "[标识]")
                    .take(150)
                issues += listOfNotNull(error.javaClass.simpleName, method, summary).joinToString(" ")
                throw error
            }
        }
        val stages = mutableListOf<String>()
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            stages += when {
                request.url.queryParameter("q") == "测试书" -> "search-fixture"
                "device_register" in request.url.encodedPath -> "register-fixture"
                "/detail/" in request.url.encodedPath -> "detail-fixture"
                "/directory/" in request.url.encodedPath -> "directory-fixture"
                else -> "other-fixture"
            }
            val body = when {
                request.url.queryParameter("q") == "测试书" ->
                    """{"data":{"ret_data":[{"title":"<em>测试</em>书","author":"作者","book_id":"1234567890123456789"}]}}"""
                "device_register" in request.url.encodedPath -> """{"device_id_str":"1234567890123456789","install_id_str":"1234567890123456788"}"""
                "/detail/" in request.url.encodedPath -> """{"code":0,"data":{"book_info":{"book_name":"测试书","author":"作者"}}}"""
                "/directory/" in request.url.encodedPath -> """{"data":{"item_data_list":[{"item_id":"1234567890123456787","title":"测试章"}]}}"""
                else -> "<html>fixture</html>"
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body(body.toResponseBody()).build()
        }.build()
        val parsed = mutableListOf<String>()
        val observer = SourceRuleParser { id, _, rule ->
            assertEquals(source.id, id)
            parsed += rule
            null
        }
        val engine = BookSourceEngine(SourceHttpClient(transport), scriptRuntime = traced, ruleParsers = listOf(observer))
        val hit = engine.search(source, "测试书").items.single()
        assertEquals("测试书", hit.title)
        val detail = engine.getDetail(source, hit.bookUrl, hit.variables)
        assertEquals("测试书", detail.title, "$stages $issues")
        val toc = engine.getToc(source, detail.tocUrl, bookUrl = hit.bookUrl, variables = detail.variables)
        assertTrue(toc.any { it.title == "测试章" }, "$stages $issues")
        assertEquals(1, stages.count { it == "search-fixture" }, stages.toString())
        assertEquals(1, stages.count { it == "detail-fixture" }, stages.toString())
        assertEquals(1, stages.count { it == "directory-fixture" }, stages.toString())
        assertTrue(source.ruleBookInfo!!.init in parsed)
        assertTrue(source.ruleToc!!.chapterList in parsed)
    }

    @Test fun 番茄正文请求限流时不运行脚本或重试() = runBlocking {
        val source = reference()
        var requests = 0
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            requests++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(429).message("Fixture").header("Retry-After", "60")
                .body("<html>限流提示</html>".toResponseBody()).build()
        }.build()
        val engine = BookSourceEngine(SourceHttpClient(transport), scriptRuntime = RhinoScriptRuntime())
        val error = assertFailsWith<SourceHttpClient.HttpStatusException> {
            engine.getContent(source, "${source.baseUrl}/page/1234567890123456789#1234567890123456787")
        }
        assertEquals(429, error.code)
        assertEquals(1, requests)
    }
}
