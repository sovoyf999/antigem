package ai.antigem.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the user sees in an ```html_app card depends on the document [themedPage] hands to WebView.
 *
 * The bug these guard: a page written as a whole document was returned untouched, so a page without a viewport was
 * laid out at WebView's 980 px default and the card showed a narrow slice of it with empty space below (the card is
 * ~400 dp wide). The fix must add the missing viewport and nothing else — an earlier version also forced
 * `* { margin: 0 }` and a centred flex `body`, which broke pages that brought their own layout.
 */
class InteractiveUiDocumentTest {

    private val document = """
        <!DOCTYPE html>
        <html>
        <head>
            <title>Sun</title>
            <style>
                body { display: grid; place-items: center; height: 100vh; background: #123; }
            </style>
        </head>
        <body><div class="sun"></div></body>
        </html>
    """.trimIndent()

    /** The symptom: without a viewport the page is laid out at 980 px and only a corner shows. */
    @Test
    fun `a whole document without a viewport gets one`() {
        val out = themedPage(document, isDark = true)
        assertTrue("a document needs a viewport or WebView lays it out at 980 px", out.contains("name=\"viewport\""))
        assertTrue("the page's own styles must survive", out.contains("place-items: center"))
    }

    /** The page's own layout is not rewritten: no reset, no forced centring. */
    @Test
    fun `a whole document keeps its own layout`() {
        val out = themedPage(document, isDark = true)
        assertFalse("a document must not get a `*` reset", out.contains("* { box-sizing"))
        assertFalse("a document must not be forced into a centred flex body", out.contains("justify-content: center"))
        assertFalse("the chat theme is not injected into a document", out.contains("--card-bg"))
    }

    @Test
    fun `a viewport the page already has is kept, not duplicated`() {
        val withViewport = document.replace(
            "<title>Sun</title>",
            "<title>Sun</title><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
        )
        val out = themedPage(withViewport, isDark = false)
        assertEquals("the page's own viewport must not be doubled", 1, Regex("name=\"viewport\"").findAll(out).count())
    }

    @Test
    fun `a charset is added when the document has none`() {
        val out = themedPage(document, isDark = false)
        assertTrue("non-ASCII text needs a charset", out.contains("charset=\"UTF-8\""))
        val declared = document.replace("<title>", "<meta charset=\"utf-8\"><title>")
        assertEquals("a declared charset must not be doubled", 1,
            Regex("charset", RegexOption.IGNORE_CASE).findAll(themedPage(declared, isDark = false)).count())
    }

    @Test
    fun `the viewport goes inside the head`() {
        val out = themedPage(document, isDark = false)
        val headEnd = out.indexOf("</head>")
        val viewportAt = out.indexOf("name=\"viewport\"")
        assertTrue("the viewport must be inside <head>", viewportAt in 0 until headEnd)
    }

    @Test
    fun `a document without a head still gets both tags`() {
        val out = themedPage("<html><body><p>hi</p></body></html>", isDark = false)
        assertTrue(out.contains("name=\"viewport\""))
        assertTrue(out.contains("charset=\"UTF-8\""))
        assertTrue("the body must survive", out.contains("<p>hi</p>"))
    }

    @Test
    fun `a document with no html or head at all is still completed`() {
        val out = themedPage("<div>bare</div>", isDark = false)
        assertTrue(out.contains("name=\"viewport\""))
        assertTrue(out.contains("<div>bare</div>"))
    }

    /** A fragment is not a document: it is wrapped, and there the chat theme and a readable default apply. */
    @Test
    fun `a fragment is wrapped with the chat theme`() {
        val out = themedPage("<div class=\"sun\"></div>", isDark = true)
        assertTrue(out.contains("<!DOCTYPE html>"))
        assertTrue("a fragment gets the chat colours", out.contains("--card-bg"))
        assertTrue(out.contains("name=\"viewport\""))
        assertTrue(out.contains("<div class=\"sun\"></div>"))
    }

    /**
     * The centring that broke layouts was on `body` itself. A fragment may still be centred, but a fragment that
     * carries its own full-height layout must not have its children's layout dictated.
     */
    @Test
    fun `a fragment uses dvh rather than vh`() {
        val out = themedPage("<p>x</p>", isDark = false)
        assertFalse("100vh is the window on Android (keyboard included)", out.contains("min-height: 100vh"))
        assertTrue("dvh follows the visible area", out.contains("100dvh"))
    }
}
