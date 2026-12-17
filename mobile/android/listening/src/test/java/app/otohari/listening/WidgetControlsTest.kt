package app.otohari.listening

import org.junit.Assert.*
import org.junit.Test

class WidgetControlsTest {
    @Test fun allButtonsRequireTheCurrentListenerAndAnActiveQueue() {
        val calls = mutableListOf<WidgetControls.Command>()
        var view: WidgetControls.Display? = null
        val widget = WidgetControls { view = it }
        widget.attach { calls.add(it) }
        widget.show("Artist’s song", "Artist", true)
        val buttons = WidgetControls.Command.entries.map(view!!::action)
        buttons.forEach(widget::receive)
        assertEquals(WidgetControls.Command.entries, calls)
        calls.clear()
        widget.show(null, "", false)
        assertNull(view)
        buttons.forEach(widget::receive)
        widget.detach()
        widget.attach { calls.add(it) }
        widget.show("Artist’s song", "Artist", false)
        buttons.forEach(widget::receive)
        widget.receive(null)
        widget.receive("TOGGLE")
        assertTrue(calls.isEmpty())
        widget.receive(view!!.action(WidgetControls.Command.Toggle))
        assertEquals(listOf(WidgetControls.Command.Toggle), calls)
        widget.detach()
        assertNull(view)
    }

    @Test fun staleControlsDoNotToggleOrSkipTheNewSong() {
        val calls = mutableListOf<WidgetControls.Command>()
        var view: WidgetControls.Display? = null
        val widget = WidgetControls { view = it }
        widget.attach { calls.add(it) }
        widget.show("First", "Artist", true)
        val pause = view!!.action(WidgetControls.Command.Toggle)
        val next = view!!.action(WidgetControls.Command.Next)
        widget.show("First", "Artist", false)
        widget.receive(pause)
        widget.show("Second", "Artist", true)
        widget.receive(pause)
        widget.receive(next)
        assertTrue(calls.isEmpty())
        widget.receive(view!!.action(WidgetControls.Command.Toggle))
        assertEquals(listOf(WidgetControls.Command.Toggle), calls)
    }

    @Test fun boundedMetadataAndNoRepaintForIdenticalEvents() {
        val views = mutableListOf<WidgetControls.Display?>()
        val widget = WidgetControls { views.add(it) }
        widget.attach {}
        repeat(3) { widget.show("t".repeat(50000), "a".repeat(50000), true) }
        assertEquals(2, views.size)
        assertEquals(256, views.last()!!.artist.length)
        assertEquals(256, views.last()!!.title.length)
        assertTrue(views.last()!!.playing)
        widget.show("song", "artist", false)
        assertFalse(views.last()!!.playing)
        widget.refresh()
        assertEquals(4, views.size)
        widget.detach()
        widget.show("late", "ignored", true)
        assertNull(views.last())
    }
}
