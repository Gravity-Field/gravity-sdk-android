package ai.gravityfield.gravity_sdk.ui

import android.view.MotionEvent
import android.view.KeyEvent
import android.view.Window
import java.util.WeakHashMap

/** Observe a complete outside gesture without stealing a ScrollView/Compose gesture from its host. */
internal object TooltipTouchRouting {
    private class Route(val original:Window.Callback) {
        val listeners=linkedMapOf<Any,(MotionEvent)->Boolean?>()
        val keyListeners=linkedMapOf<Any,(KeyEvent)->Boolean>()
        val callback=object:Window.Callback by original {
            override fun dispatchKeyEvent(event:KeyEvent):Boolean {
                if(keyListeners.values.toList().asReversed().any { it(event) }) return true
                return original.dispatchKeyEvent(event)
            }
            override fun dispatchTouchEvent(event:MotionEvent):Boolean {
                val consume=listeners.values.toList().asReversed().firstNotNullOfOrNull { it(event) } ?: false
                val handled=original.dispatchTouchEvent(event)
                return consume || handled
            }
        }
    }
    private val routes=WeakHashMap<Window,Route>()
    fun register(window:Window,owner:Any,listener:(MotionEvent)->Boolean?,keyListener:(KeyEvent)->Boolean = { false }) {
        val route=routes.getOrPut(window) { Route(window.callback).also { window.callback=it.callback } }
        route.listeners[owner]=listener
        route.keyListeners[owner]=keyListener
    }
    fun unregister(window:Window,owner:Any) {
        val route=routes[window] ?: return
        route.listeners.remove(owner)
        route.keyListeners.remove(owner)
        if(route.listeners.isEmpty()) {
            if(window.callback===route.callback) window.callback=route.original
            routes.remove(window)
        }
    }
}
