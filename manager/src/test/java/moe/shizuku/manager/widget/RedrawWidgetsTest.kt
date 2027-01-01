package moe.shizuku.manager.widget

import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.concurrent.thread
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

    @Test(timeout = 10_000)
    fun `what was read last is drawn last`() {
        val switch = Any()
        val shown = Collections.synchronizedList(mutableListOf<Boolean?>())
        val isRead = CountDownLatch(1)
        val mayDraw = CountDownLatch(1)
        val older = thread {
            showLatest(
                switch,
                {
                    isRead.countDown()
                    mayDraw.await()
                    true
                },
                shown::add,
            )
        }
        isRead.await()
        val newer = thread { showLatest(switch, { false }, shown::add) }
        // Until the newer one waits for its turn, or has overtaken the older one.
        while (newer.state !in setOf(Thread.State.BLOCKED, Thread.State.TERMINATED)) Thread.onSpinWait()
        mayDraw.countDown()
        listOf(older, newer).forEach { it.join() }
        assertEquals(listOf(true, false), shown)
    }
}
