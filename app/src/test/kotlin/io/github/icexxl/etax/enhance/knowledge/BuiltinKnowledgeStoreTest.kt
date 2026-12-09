package io.github.icexxl.etax.enhance.knowledge

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BuiltinKnowledgeStoreTest {
    @Test
    fun loadsAll78BundledEntriesAndResolvesCarefulTargets() {
        val assetDir = File("src/main/assets")
            .takeIf { it.exists() }
            ?: File("app/src/main/assets")
        val store = BuiltinKnowledgeStore { path ->
            val file = File(assetDir, path)
            if (file.exists()) file.readText(Charsets.UTF_8) else null
        }

        val entries = store.allEntries()
        assertEquals(78, entries.size)
        assertEquals(49, entries.count { it.kind == "app" })
        assertEquals(29, entries.count { it.kind == "site" })

        val xhs = store.findByPackage("com.xingin.xhs")
        assertNotNull(xhs)
        assertTrue(store.isCarefulPackage("com.xingin.xhs"))
        assertFalse(store.isCarefulPackage("com.eg.android.AlipayGphone"))

        assertTrue(store.isCarefulUrl("https://www.zhipin.com/web/geek/jobs"))
        assertTrue(store.isCarefulHost("zhipin.com"))

        val body = store.readBody(xhs!!, maxChars = 400)
        assertNotNull(body)
        assertFalse(body!!.startsWith("---"))
    }

    @Test
    fun runKnowledgeInjectorDedupsAndCapsPerRun() {
        val index = """
            {"version":1,"entries":[
              {"kind":"app","name":"a1","display":"A1","packages":["p.a"],"domains":[],"aliases":[],"pace":"careful","description":"d1","path":"a1.md"},
              {"kind":"app","name":"a2","display":"A2","packages":["p.b"],"domains":[],"aliases":[],"pace":"","description":"d2","path":"a2.md"},
              {"kind":"site","name":"s1","display":"S1","packages":[],"domains":["s.com"],"aliases":[],"pace":"careful","description":"d3","path":"s1.md"},
              {"kind":"site","name":"s2","display":"S2","packages":[],"domains":["t.com"],"aliases":[],"pace":"","description":"d4","path":"s2.md"}
            ]}
        """.trimIndent()
        val files = mapOf(
            "etax-knowledge/index.json" to index,
            "etax-knowledge/a1.md" to "---\nname: a1\n---\nGuide A1 body",
            "etax-knowledge/a2.md" to "---\nname: a2\n---\nGuide A2 body",
            "etax-knowledge/s1.md" to "---\nname: s1\n---\nGuide S1 body",
            "etax-knowledge/s2.md" to "---\nname: s2\n---\nGuide S2 body",
        )
        val store = BuiltinKnowledgeStore { files[it] }
        val injector = RunKnowledgeInjector(store, maxEntriesPerRun = 3)

        val j1 = JSONObject()
        assertTrue(injector.injectAppIfNeeded("p.a", j1))
        assertEquals("Guide A1 body", j1.getJSONObject("app_knowledge").getString("guide"))

        val j1Dup = JSONObject()
        assertFalse(injector.injectAppIfNeeded("p.a", j1Dup))
        assertNull(j1Dup.optJSONObject("app_knowledge"))

        assertTrue(injector.injectAppIfNeeded("p.b", JSONObject()))
        assertTrue(injector.injectSiteIfNeeded("https://m.s.com/abc", JSONObject()))
        // 达到单次 run 上限 3 条后，第 4 条不再注入
        assertFalse(injector.injectSiteIfNeeded("https://t.com", JSONObject()))
    }
}
