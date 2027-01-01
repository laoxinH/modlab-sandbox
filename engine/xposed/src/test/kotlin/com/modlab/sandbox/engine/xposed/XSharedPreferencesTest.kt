package com.modlab.sandbox.engine.xposed

import android.app.AndroidAppHelper
import android.content.SharedPreferences
import com.modlab.sandbox.core.error.AppResult
import de.robv.android.xposed.XSharedPreferences
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.Reader
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.nio.file.Path
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants
import javax.xml.stream.XMLStreamReader

class XSharedPreferencesTest {
    private val noOpBackend = object : ArtHookBackend {
        override fun isAvailable(): Boolean = true

        override fun initialize(): AppResult<Unit> = AppResult.Success(Unit)

        override fun hook(target: Executable, hookerObject: Any, callbackMethod: Method): AppResult<Executable> =
            AppResult.Success(target)

        override fun unhook(target: Executable): AppResult<Unit> = AppResult.Success(Unit)

        override fun deoptimize(target: Executable): AppResult<Unit> = AppResult.Success(Unit)

        override fun isHooked(target: Executable): Boolean = false
    }

    @AfterEach
    fun tearDown() {
        LegacyXposedRuntime.detachAll()
    }

    private fun samplePrefsXml(): String = """
        <?xml version='1.0' encoding='utf-8' standalone='yes' ?>
        <map>
            <string name="greeting">hello &amp; world</string>
            <string name="empty_str" />
            <int name="count" value="42" />
            <long name="ts" value="9876543210123" />
            <float name="ratio" value="3.25" />
            <boolean name="enabled" value="true" />
            <set name="tags">
                <string>alpha</string>
                <string>beta</string>
            </set>
            <extra name="ignored_nested">
                <string name="nested_leak">must_not_appear</string>
            </extra>
            <int name="bad_int" value="not_numeric" />
            <null name="removed" />
        </map>
    """.trimIndent()

    @Test
    fun `parses all SharedPreferences XML types via XmlPullParser and XSharedPreferences`(@TempDir tempDir: Path) {
        val xml = samplePrefsXml()

        // 1. Directly exercise the Android XmlPullParser state machine using a JDK StAX adapter.
        val parseMethod = Class.forName("de.robv.android.xposed.XSharedPreferencesXmlParser")
            .getDeclaredMethod("parseWithPullParser", InputStream::class.java, XmlPullParser::class.java)
            .apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val pullMap = parseMethod.invoke(
            null,
            ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)),
            StaxXmlPullParserAdapter(),
        ) as Map<String, Any?>
        assertEquals("hello & world", pullMap["greeting"])
        assertEquals("", pullMap["empty_str"])
        assertEquals(42, pullMap["count"])
        assertEquals(9876543210123L, pullMap["ts"])
        assertEquals(3.25f, pullMap["ratio"])
        assertEquals(true, pullMap["enabled"])
        assertEquals(setOf("alpha", "beta"), pullMap["tags"])
        assertFalse(pullMap.containsKey("bad_int"))
        assertFalse(pullMap.containsKey("nested_leak"))

        // 2. Exercise public XSharedPreferences implementing android.content.SharedPreferences.
        val prefFile = tempDir.resolve("prefs.xml").toFile().apply { writeText(xml) }
        val prefs: SharedPreferences = XSharedPreferences(prefFile)
        assertEquals("hello & world", prefs.getString("greeting", "fallback"))
        assertEquals("", prefs.getString("empty_str", "fallback"))
        assertEquals(42, prefs.getInt("count", -1))
        assertEquals(9876543210123L, prefs.getLong("ts", -1L))
        assertEquals(3.25f, prefs.getFloat("ratio", -1f))
        assertTrue(prefs.getBoolean("enabled", false))
        assertEquals(setOf("alpha", "beta"), prefs.getStringSet("tags", emptySet()))
        assertTrue(prefs.contains("greeting"))
        assertFalse(prefs.contains("missing"))
        assertEquals(7, prefs.all.size)
        assertThrows(UnsupportedOperationException::class.java) { prefs.edit() }
    }

    @Test
    fun `detects file modifications and reloads updated values cleanly`(@TempDir tempDir: Path) {
        val prefFile = tempDir.resolve("live.xml").toFile()
        prefFile.writeText("""<map><string name="k">v1</string><int name="n" value="1" /></map>""")

        val prefs = XSharedPreferences(prefFile)
        assertEquals("v1", prefs.getString("k", "def"))
        assertEquals(1, prefs.getInt("n", 0))
        assertFalse(prefs.hasFileChanged())

        prefFile.writeText("""<map><string name="k">v2-updated</string><int name="n" value="99" /></map>""")
        prefFile.setLastModified(prefFile.lastModified() + 5_000L)

        assertTrue(prefs.hasFileChanged())
        prefs.reload()
        assertFalse(prefs.hasFileChanged())
        assertEquals("v2-updated", prefs.getString("k", "def"))
        assertEquals(99, prefs.getInt("n", 0))
    }

    @Test
    fun `resolves SANDBOX_SAME_UID shared_prefs across userId and falls back safely when missing or corrupt`(
        @TempDir tempDir: Path,
    ) {
        val sandboxRoot = tempDir.resolve("sandbox").toFile()
        val modulePrefs = File(sandboxRoot, "users/0/data/com.legacy.cfg/shared_prefs/com.legacy.cfg_preferences.xml")
        modulePrefs.parentFile!!.mkdirs()
        modulePrefs.writeText("""<map><boolean name="ad_block" value="true" /></map>""")

        LegacyXposedRuntime.bind(
            dispatcher = XposedChainDispatcher(noOpBackend),
            logSink = ModuleAwareXposedLogSink.NO_OP,
            sandboxRoot = sandboxRoot.absolutePath,
            userId = 2,
        )

        // Even when guest runs in clone userId=2, SANDBOX_SAME_UID module prefs under user 0 are resolved.
        val prefs = XSharedPreferences("com.legacy.cfg")
        assertEquals(modulePrefs, prefs.file)
        assertTrue(prefs.makeWorldReadable())
        assertTrue(prefs.getBoolean("ad_block", false))

        // Explicit /data/data/<pkg>/shared_prefs/<name>.xml File also resolves to SANDBOX_SAME_UID copy.
        val explicitAndroidPath = File("/data/data/com.legacy.cfg/shared_prefs/com.legacy.cfg_preferences.xml")
        val explicitPrefs = XSharedPreferences(explicitAndroidPath)
        assertEquals(modulePrefs, explicitPrefs.file)
        assertTrue(explicitPrefs.makeWorldReadable())
        assertTrue(explicitPrefs.getBoolean("ad_block", false))

        // Missing or malformed XML safely returns default values without throwing.
        val missingPrefs = XSharedPreferences(tempDir.resolve("does_not_exist.xml").toFile())
        assertFalse(missingPrefs.makeWorldReadable())
        assertEquals("default", missingPrefs.getString("any", "default"))
        assertEquals(123, missingPrefs.getInt("any", 123))

        val corruptFile = tempDir.resolve("corrupt.xml").toFile().apply { writeText("<<<broken xml") }
        val corruptPrefs = XSharedPreferences(corruptFile)
        assertEquals("safe", corruptPrefs.getString("any", "safe"))
        assertTrue(corruptPrefs.all.isEmpty())
        // Once rewritten with valid XML, reload() recovers without requiring a timestamp bump.
        corruptFile.writeText("""<map><string name="any">recovered</string></map>""")
        assertTrue(corruptPrefs.hasFileChanged())
        corruptPrefs.reload()
        assertEquals("recovered", corruptPrefs.getString("any", "safe"))

        @Suppress("DEPRECATION")
        val helperPrefs = AndroidAppHelper.getDefaultSharedPreferencesForPackage("com.legacy.cfg")
        assertTrue(helperPrefs.getBoolean("ad_block", false))
        modulePrefs.writeText("""<map><boolean name="ad_block" value="false" /></map>""")
        modulePrefs.setLastModified(modulePrefs.lastModified() + 5_000L)
        @Suppress("DEPRECATION")
        AndroidAppHelper.reloadSharedPreferencesIfNeeded(helperPrefs)
        assertFalse(helperPrefs.getBoolean("ad_block", true))
        assertEquals("android", AndroidAppHelper.currentPackageName())
        assertEquals("android", AndroidAppHelper.currentProcessName())
    }

    /** Minimal JDK StAX-backed [XmlPullParser] adapter exercising [XSharedPreferencesXmlParser]'s pull path. */
    private class StaxXmlPullParserAdapter : XmlPullParser {
        private lateinit var reader: XMLStreamReader
        private var currentEvent = XmlPullParser.START_DOCUMENT
        private var currentDepth = 0
        private var decrementOnNext = false

        override fun setInput(inputStream: InputStream, inputEncoding: String?) {
            val factory = XMLInputFactory.newInstance()
            reader = if (inputEncoding != null) {
                factory.createXMLStreamReader(inputStream, inputEncoding)
            } else {
                factory.createXMLStreamReader(inputStream)
            }
            currentEvent = XmlPullParser.START_DOCUMENT
            currentDepth = 0
            decrementOnNext = false
        }

        override fun getEventType(): Int = currentEvent

        override fun getDepth(): Int = currentDepth

        override fun getName(): String? = when (currentEvent) {
            XmlPullParser.START_TAG, XmlPullParser.END_TAG -> reader.localName
            else -> null
        }

        override fun getAttributeValue(namespace: String?, name: String?): String? {
            if (currentEvent != XmlPullParser.START_TAG || name == null) return null
            return reader.getAttributeValue(namespace, name)
        }

        override fun next(): Int {
            if (decrementOnNext) {
                currentDepth--
                decrementOnNext = false
            }
            var resolved = XmlPullParser.END_DOCUMENT
            while (reader.hasNext()) {
                val mapped = mapNextEvent(reader.next())
                if (mapped != null) {
                    resolved = mapped
                    break
                }
            }
            currentEvent = resolved
            return resolved
        }

        private fun mapNextEvent(staxEvent: Int): Int? = when (staxEvent) {
            XMLStreamConstants.START_ELEMENT -> {
                currentDepth++
                XmlPullParser.START_TAG
            }

            XMLStreamConstants.END_ELEMENT -> {
                decrementOnNext = true
                XmlPullParser.END_TAG
            }

            XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> XmlPullParser.TEXT

            XMLStreamConstants.END_DOCUMENT -> XmlPullParser.END_DOCUMENT

            else -> null
        }

        override fun nextText(): String {
            val sb = StringBuilder()
            while (reader.hasNext()) {
                when (reader.next()) {
                    XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> sb.append(reader.text)

                    XMLStreamConstants.END_ELEMENT -> {
                        currentEvent = XmlPullParser.END_TAG
                        decrementOnNext = true
                        return sb.toString()
                    }
                }
            }
            return sb.toString()
        }

        override fun setFeature(name: String?, state: Boolean) = Unit

        override fun getFeature(name: String?): Boolean = false

        override fun setProperty(name: String?, value: Any?) = Unit

        override fun getProperty(name: String?): Any? = null

        override fun setInput(inReader: Reader?) = throw UnsupportedOperationException()

        override fun getInputEncoding(): String? = null

        override fun defineEntityReplacementText(entityName: String?, replacementText: String?) = Unit

        override fun getNamespaceCount(depth: Int): Int = 0

        override fun getNamespacePrefix(pos: Int): String? = null

        override fun getNamespaceUri(pos: Int): String? = null

        override fun getNamespace(prefix: String?): String? = null

        override fun getPositionDescription(): String = ""

        override fun getLineNumber(): Int = -1

        override fun getColumnNumber(): Int = -1

        override fun isWhitespace(): Boolean = false

        override fun getText(): String = ""

        override fun getTextCharacters(holderForStartAndLength: IntArray?): CharArray = CharArray(0)

        override fun getNamespace(): String = ""

        override fun getPrefix(): String? = null

        override fun isEmptyElementTag(): Boolean = false

        override fun getAttributeCount(): Int = 0

        override fun getAttributeNamespace(index: Int): String = ""

        override fun getAttributeName(index: Int): String = ""

        override fun getAttributePrefix(index: Int): String? = null

        override fun getAttributeType(index: Int): String = "CDATA"

        override fun isAttributeDefault(index: Int): Boolean = false

        override fun getAttributeValue(index: Int): String = ""

        override fun nextToken(): Int = next()

        override fun require(type: Int, namespace: String?, name: String?) = Unit

        override fun nextTag(): Int = next()
    }
}
