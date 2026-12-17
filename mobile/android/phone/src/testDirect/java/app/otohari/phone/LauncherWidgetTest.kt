package app.otohari.phone

import android.appwidget.AppWidgetManager
import android.view.View
import android.widget.TextView
import app.otohari.listening.WidgetControls
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PhoneApplication::class)
class LauncherWidgetTest {
    @Test fun originalLauncherComponentReusesViewsThroughPreviewAndQueueChanges() {
        val context = RuntimeEnvironment.getApplication()
        val host = shadowOf(AppWidgetManager.getInstance(context))
        val id = host.createWidget(app.droppedneedle.mobile.PlayerWidget::class.java, R.layout.player_widget)
        fun view(child: Int): View = host.getViewFor(id).findViewById(child)
        fun text() = (view(R.id.widget_title) as TextView).text.toString()

        PlayerWidget.render(context, WidgetControls.Display("Opening", "Band", true, true))
        assertEquals("Opening", text())
        assertEquals(context.getString(R.string.widget_pause), view(R.id.widget_toggle).contentDescription)
        assertEquals(View.VISIBLE, view(R.id.widget_next).visibility)

        PlayerWidget.render(context, null)
        assertEquals(context.getString(R.string.app_name), text())
        assertEquals(View.GONE, view(R.id.widget_previous).visibility)
        assertEquals(View.GONE, view(R.id.widget_next).visibility)

        PlayerWidget.render(context, WidgetControls.Display("Last song", "Band", false, false))
        assertEquals("Last song", text())
        assertEquals(context.getString(R.string.widget_play), view(R.id.widget_toggle).contentDescription)
        assertEquals(View.VISIBLE, view(R.id.widget_previous).visibility)
        assertEquals(View.GONE, view(R.id.widget_next).visibility)

        PlayerWidget.render(context, WidgetControls.Display("Last song", "Band", false, true))
        assertEquals(View.VISIBLE, view(R.id.widget_next).visibility)
    }
}
