package moe.shizuku.manager.widget

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element

class RedrawWidgetsTest {
    private fun Element.children(tag: String): List<Element> {
        val found = getElementsByTagName(tag)
        return (0 until found.length).map { found.item(it) as Element }
    }

    @Test
    fun `every widget of the manifest is redrawn`() {
        val manifest =
            DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val declared =
            manifest.documentElement
                .children("receiver")
                .filter { receiver ->
                    receiver.children("action").any {
                        it.getAttribute("android:name") == "android.appwidget.action.APPWIDGET_UPDATE"
                    }
                }
                .map { it.getAttribute("android:name").substringAfterLast('.') }
        assertEquals(declared.sorted(), WIDGETS.map { it::class.java.simpleName }.sorted())
    }
}
