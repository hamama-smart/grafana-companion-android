package io.github.yogevm15.grafana.dashboard.panels.canvas

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import io.github.yogevm15.grafana.dashboard.chart.drawSvg
import io.github.yogevm15.grafana.dashboard.chart.parseSvg
import io.github.yogevm15.grafana.dashboard.numbers
import io.github.yogevm15.grafana.dashboard.panel
import io.github.yogevm15.grafana.dashboard.props
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.texts
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class CanvasTest {
    /** The color in the middle of each cell when [svg] is drawn on 40 by 40. */
    private fun pixel(svg: String, x: Int, y: Int, tint: Color? = null): Int {
        val picture = parseSvg(svg) ?: error("No picture")
        val bitmap = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap.asImageBitmap()), Size(40f, 40f)) { drawSvg(picture, tint = tint) }
        return bitmap.getPixel(x, y)
    }

    private fun svg(inside: String, attributes: String = "viewBox=\"0 0 10 10\"") = "<svg xmlns=\"http://www.w3.org/2000/svg\" $attributes>$inside</svg>"
    private val red = 0xFFFF0000.toInt()
    private val blue = 0xFF0000FF.toInt()

    @Test fun svgColors() {
        val rect = "<rect width='10' height='10'/>"
        assertEquals(0xFF000000.toInt(), pixel(svg(rect), 20, 20))
        assertEquals(red, pixel(svg(rect), 20, 20, Color.Red))
        assertEquals(red, pixel(svg(rect, "viewBox='0 0 10 10' fill='#123'"), 20, 20, Color.Red))
        assertEquals("a color of its own stays", blue, pixel(svg("<rect width='10' height='10' fill='#00f'/>"), 20, 20, Color.Red))
        assertEquals(red, pixel(svg("<g color='red'><rect width='10' height='10' fill='currentColor'/></g>"), 20, 20))
        assertEquals(blue, pixel(svg("<style>.a{fill:#0f0} #b{fill:blue}</style><rect id='b' class='a' width='10' height='10' fill='red'/>"), 20, 20))
        assertEquals(blue, pixel(svg("<rect style='fill:blue' width='10' height='10' fill='red'/>"), 20, 20))
    }

    @Test fun svgShapes() {
        assertEquals("a hole", 0, pixel(svg("<path fill-rule='evenodd' d='M0 0h10v10H0zM3 3h4v4H3z'/>"), 20, 20))
        // The flags of the arcs stick to what follows, as in icons made small.
        assertEquals(red, pixel(svg("<path fill='red' d='M0 5a5 5 0 0110 0 5 5 0 01-10 0z'/>"), 20, 20))
        assertEquals(red, pixel(svg("<g transform='translate(5 5) rotate(90) scale(2)'><rect width='2' height='2' fill='red'/></g>"), 10, 30))
        assertEquals(red, pixel(svg("<defs><circle id='c' r='2' fill='red'/></defs><use href='#c' x='5' y='5'/>"), 20, 20))
        assertEquals(0, pixel(svg("<clipPath id='l'><path d='M0 0h2v10H0z'/></clipPath><rect clip-path='url(#l)' width='10' height='10'/>"), 20, 20))
        val shades = "<linearGradient id='g'><stop offset='0' stop-color='red'/><stop offset='1' stop-color='blue'/></linearGradient><rect width='10' height='10' fill='url(#g)'/>"
        assertTrue(Color(pixel(svg(shades), 2, 20)).red > 0.8f)
        assertTrue(Color(pixel(svg(shades), 38, 20)).blue > 0.8f)
        // What comes before a mistake is drawn.
        assertEquals(red, pixel(svg("<path fill='red' d='M0 0h10v10H0z L oops'/>"), 20, 20))
    }

    @Test fun svgMasks() {
        fun alphaOf(inside: String, x: Int = 20) = pixel(svg(inside), x, 20) ushr 24
        val rect = "<rect width='10' height='10' fill='#00f'"
        // As Canva writes that something is faint.
        val faint = "<filter id='w'><feColorMatrix values='0 0 0 0 1 0 0 0 0 1 0 0 0 0 1 0 0 0 1 0' color-interpolation-filters='sRGB'/></filter>" +
            "<mask id='m'><g filter='url(#w)'><rect x='-5' y='-5' width='30' height='30' fill='#000' fill-opacity='0.2'/></g></mask>"
        assertEquals(51f, alphaOf("<defs>$faint</defs><g mask='url(#m)'>$rect/></g>").toFloat(), 2f)
        assertEquals("nothing else gets faint", 255, alphaOf("<defs>$faint</defs>$rect mask='url(#m)'/>$rect/>"))
        val half = "<mask id='m'><rect width='5' height='10' fill='white'/><rect x='5' width='5' height='10' fill='black'/></mask>$rect mask='url(#m)'/>"
        assertEquals(blue, pixel(svg(half), 10, 20))
        assertEquals("black hides", 0, alphaOf(half, 30))
        assertEquals("so does what a mask leaves out", 0, alphaOf("<mask id='m'><rect width='2' height='10' fill='white'/></mask>$rect mask='url(#m)'/>"))
        assertEquals(128f, alphaOf("<mask id='m' style='mask-type:alpha'><rect width='10' height='10' fill='black' opacity='.5'/></mask>$rect mask='url(#m)'/>").toFloat(), 2f)
        assertEquals("inside of what moves", blue, pixel(svg("<mask id='m'><rect width='2' height='2' fill='white'/></mask><g transform='translate(6 4)'>$rect mask='url(#m)'/></g>"), 28, 20))
        // Pictures aren't drawn, so such a mask would hide all.
        assertEquals(255, alphaOf("<mask id='m'><image width='10' height='10' href='data:image/png;base64,AA=='/></mask>$rect mask='url(#m)'/>"))
        assertEquals("one that uses itself ends", true, parseSvg(svg("<mask id='m'><rect width='9' height='9' fill='white' mask='url(#m)'/></mask>$rect mask='url(#m)'/>")) != null)
    }

    @Test fun svgIsSafe() {
        assertNull(parseSvg("not a picture"))
        assertNull(parseSvg("<svg><rect"))
        assertNull(parseSvg("<html><svg/></html>"))
        assertNull("only what draws counts", parseSvg(svg("<script>alert(1)</script><image href='http://example.com/a.png'/>")))
        // Each refers to the one before ten times, and one to itself.
        val bomb = (1..12).joinToString("") { n -> "<g id='g$n'>" + "<use href='#g${n - 1}'/>".repeat(10) + "</g>" }
        parseSvg(svg("<defs><g id='g0'><rect width='1' height='1'/></g>$bomb</defs><use href='#g12'/><g id='x'><use href='#x'/></g><rect width='1' height='1'/>"))
        assertNull(parseSvg("<svg>" + "<g>".repeat(5000)))
        val drawn = parseSvg("<!DOCTYPE svg [<!ENTITY ns \"x\">]>" + svg("<circle cx='5' cy='5' r='5'/>", "width='24px' height='48'"))
        assertNotNull(drawn)
        assertEquals(24f, drawn!!.width)
        assertEquals(48f, drawn.height)
    }

    private fun plan(vararg elements: String, columns: Int = 12, rows: Int = 10) =
        planOf(rootOf(JSONObject("""{"root":{"type":"frame","elements":[${elements.joinToString()}]}}""")), columns, rows)

    private fun box(placement: String, constraint: String = "{}", more: String = "") =
        """{"type":"rectangle","name":"a","placement":$placement,"constraint":$constraint,"background":{"color":{"fixed":"red"}}$more}"""

    @Test fun placesByConstraint() {
        // 12 columns are 784 px wide, 10 rows 336 high.
        fun spot(placement: String, h: String, v: String) = plan(box(placement, """{"horizontal":"$h","vertical":"$v"}""")).spots.single().box
        val left = spot("""{"left":10,"top":20,"width":100,"height":50}""", "left", "top")
        assertEquals(Offset(10f, 20f), left.topLeft)
        val right = spot("""{"right":10,"bottom":20,"width":100,"height":50}""", "right", "bottom")
        assertEquals(Offset(674f, 266f), right.topLeft)
        val both = spot("""{"left":10,"right":10,"top":5,"bottom":5}""", "leftright", "topbottom")
        assertEquals(Size(764f, 326f), both.size)
        val scaled = spot("""{"left":25,"right":25,"top":50,"bottom":0}""", "scale", "scale")
        assertEquals(196f, scaled.left, 0.1f)
        assertEquals(392f, scaled.width, 0.1f)
        assertEquals(168f, scaled.top, 0.1f)
        val center = spot("""{"left":-10,"top":0,"width":100,"height":50}""", "center", "center")
        assertEquals(402f, center.center.x, 0.1f)
        assertEquals("nothing is set", Size(100f, 100f), plan("""{"type":"rectangle"}""").spots.single().size)
    }

    @Test fun framesMoveAndTurnWhatIsInside() {
        val child = box("""{"left":0,"top":0,"width":20,"height":20}""")
        val spots = plan(box("""{"left":100,"top":100,"width":100,"height":100,"rotation":90}""", more = ""","elements":[$child]""")).spots
        // The upper left corner is the upper right one now.
        assertEquals(190f, spots[1].center.x, 0.01f)
        assertEquals(110f, spots[1].center.y, 0.01f)
        assertEquals(90f, spots[1].rotation)
    }

    @Test fun showsWhatThereIs() {
        val wide = plan(box("""{"left":100,"top":100,"width":200,"height":50}"""), box("""{"left":1500,"top":100,"width":200,"height":50}"""))
        assertTrue(wide.size.width >= 1700f)
        assertTrue(wide.view.left > 50 && wide.view.right in 1700f..1750f && wide.view.height < 130)
        val pictured = planOf(rootOf(JSONObject("""{"root":{"background":{"image":{"fixed":"a.png"}},"elements":[${box("""{"left":0,"top":0,"width":600,"height":50}""")}]}}""")), 12, 10)
        assertEquals(784f, pictured.view.right)
        assertEquals("ends with its picture", 700f, pictured.view(Size(700f, 900f), "original").right)
        assertTrue("but not before an element", pictured.view(Size(100f, 900f), "original").right >= 600f)
        assertEquals("empty", plan().size, plan().view.size)
        val invisible = """{"type":"text","placement":{"left":3000,"top":0,"width":10,"height":10}}"""
        assertTrue(plan(invisible, box("""{"left":0,"top":0,"width":50,"height":50}""")).view.right < 100)
    }

    @Test fun lines() {
        val target = """{"type":"rectangle","name":"b","placement":{"left":300,"top":0,"width":100,"height":100}}"""
        fun wire(json: String) = plan(box("""{"left":0,"top":0,"width":100,"height":100}""", more = ""","connections":[$json]"""), target).wires
        assertEquals(listOf(Offset(100f, 50f), Offset(300f, 50f)), wire("""{"source":{"x":1,"y":0},"target":{"x":-1,"y":0},"targetName":"b"}""").single().points)
        assertEquals(Offset(100f, 0f), wire("""{"source":{"x":1,"y":1},"target":{"x":500,"y":40}}""").single().points[0])
        assertEquals(Offset(500f, 40f), wire("""{"source":{"x":1,"y":1},"target":{"x":500,"y":40}}""").single().points[1])
        assertEquals("to the middle", Offset(392f, 168f), wire("""{"source":{"x":1,"y":1},"target":{"x":0,"y":0}}""").single().points[1])
        assertTrue(wire("""{"source":{"x":1,"y":0},"target":{"x":0,"y":0},"targetName":"gone"}""").isEmpty())
        val bent = wire("""{"source":{"x":1,"y":0},"target":{"x":-1,"y":0},"targetName":"b","vertices":[{"x":0.5,"y":0},{"x":0.5,"y":1}],
            "sourceOriginal":{"x":100,"y":50},"targetOriginal":{"x":300,"y":90}}""").single()
        assertEquals(listOf(Offset(200f, 50f), Offset(200f, 90f)), bent.points.subList(1, 3))
        val turned = """{"type":"rectangle","name":"b","placement":{"left":300,"top":100,"width":100,"height":20,"rotation":90}}"""
        val toTurned = plan(box("""{"left":0,"top":0,"width":10,"height":10}""", more = ""","connections":[{"source":{"x":0,"y":0},"target":{"x":-1,"y":0},"targetName":"b"}]"""), turned)
        assertEquals("the box around it", 340f, toTurned.wires.single().points[1].x, 0.01f)
        val round = linePath(listOf(Offset.Zero, Offset(100f, 0f), Offset(100f, 100f)), 20f, 0f, 0f).getBounds()
        assertEquals(100f, round.right, 0.5f)
    }

    private fun values(vararg fields: io.github.yogevm15.grafana.dashboard.frame.Field, config: String = "{}") =
        Values(props(panel("canvas", fieldConfig = config), listOf(Frame(fields = fields.toList())), isDark = true).frames, Interpolator.None, true, "No data")

    @Test fun dimensions() {
        val v = values(numbers("load", 0, 100, 75, null), texts("state", "a", "up"), config = """{"defaults":{"unit":"percent","mappings":[{"type":"value","options":{"up":{"text":"Up","color":"blue","icon":"img/icons/unicons/check.svg"}}}]}}""")
        fun json(text: String) = JSONObject(text)
        assertEquals("75%", v.text(json("""{"mode":"field","field":"load"}"""))!!.full)
        assertEquals("fixed unless it says field", "x", v.text(json("""{"field":"load","fixed":"x"}"""))!!.full)
        assertEquals("No data", v.text(json("""{"mode":"field","field":"gone"}"""))!!.full)
        assertEquals("[ph]", v.text(json("""{"mode":"field","field":"gone","fixed":"[ph]"}"""))!!.full)
        assertEquals(75f, v.number(json("""{"field":"load"}""")))
        assertEquals(3f, v.number(json("""{"fixed":3}""")))
        assertEquals(8.5f, v.scale(json("""{"field":"load","min":1,"max":11}"""), 2f), 0.01f)
        assertEquals("an old one", 2f, v.scale(7, 2f))
        assertEquals(v.named("blue"), v.color(json("""{"field":"state"}""")))
        assertEquals(v.named("green"), v.color(json("""{"field":"gone","fixed":"green"}""")))
        assertEquals("public/img/icons/unicons/check.svg", v.picture(json("""{"mode":"field","field":"state"}""")))
        assertEquals("a number is no picture", null, v.picture(json("""{"mode":"field","field":"load"}""")))
        assertEquals("https://x.io/a.svg", v.picture(json("""{"fixed":"https://x.io/a.svg"}""")))
        assertEquals(Direction.FORWARD, v.direction(json("""{"mode":"field","field":"load"}""")))
        assertEquals(Direction.BOTH, v.direction("both"))
        assertEquals(Direction.REVERSE, values(numbers("n", -1)).direction(json("""{"mode":"field","field":"n"}""")))
        assertEquals(Direction.NONE, values(numbers("n", 0)).direction(json("""{"mode":"field","field":"n"}""")))
        assertEquals(Direction.FORWARD, v.direction(null))
    }

    @Test fun oldElementsStillWork() {
        val old = rootOf(JSONObject("""{"root":{"elements":[{"type":"ellipse","oneClickMode":"link","links":[{"title":"t","url":"/a"}],
            "config":{"backgroundColor":{"fixed":"red"},"borderColor":{"fixed":"blue"},"width":3}}]}}""")).children.single()
        assertEquals(3f, old.borderWidth)
        assertTrue(old.links.single().oneClick)
        assertEquals("red", old.background!!.getJSONObject("color").getString("fixed"))
    }

    @Test fun oddOptionsDontCrash() {
        listOf(
            "{}", """{"root":null}""", """{"root":{"elements":[null,3,"x",{}]}}""", """{"root":{"elements":[{"type":"?","placement":{"left":"a","width":-5,"height":1e30}}]}}""",
            """{"root":{"elements":[{"type":"text","config":{"text":"x","color":"red","size":"big"},"connections":[{},{"source":{"x":"NaN"}}],"border":{"width":-3}}]}}""",
        ).forEach { options ->
            val plan = planOf(rootOf(JSONObject(options)), 24, 8)
            sceneOf(plan, values(), Color.Black, Color.White)
            assertTrue(canvasRatio(JSONObject(options), 24, 8) > 0)
        }
    }
}
