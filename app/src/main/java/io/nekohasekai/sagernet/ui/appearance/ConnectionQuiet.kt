/******************************************************************************
 *                                                                            *
 * Copyright (C) 2021 by nekohasekai <contact-sagernet@sekai.icu>             *
 *                                                                            *
 * This program is free software: you can redistribute it and/or modify       *
 * it under the terms of the GNU General Public License as published by       *
 * the Free Software Foundation, either version 3 of the License, or          *
 *  (at your option) any later version.                                       *
 *                                                                            *
 * This program is distributed in the hope that it will be useful,            *
 * but WITHOUT ANY WARRANTY; without even the implied warranty of             *
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the              *
 * GNU General Public License for more details.                               *
 *                                                                            *
 * You should have received a copy of the GNU General Public License          *
 * along with this program. If not, see <http://www.gnu.org/licenses/>.       *
 *                                                                            *
 ******************************************************************************/

package io.nekohasekai.sagernet.ui.appearance

/**
 * Round 34: whether the proxy is connected, for the quieter background (AnimatedBackgroundView) on
 * every screen. Fed by the service callbacks (SagerConnection, and the state read when a screen binds
 * the service), never polled; listeners are called on the main thread.
 */
object ConnectionQuiet {

    @Volatile
    var connected = false
        private set

    /** Round 35: when the connection was made (SystemClock.elapsedRealtime), 0 when not connected */
    @Volatile
    var connectedSince = 0L
        private set

    private val listeners = LinkedHashSet<(Boolean) -> Unit>()

    /** called on the main thread */
    fun update(connected: Boolean) {
        if (this.connected == connected) return
        this.connected = connected
        connectedSince = if (connected) android.os.SystemClock.elapsedRealtime() else 0L
        for (listener in listeners.toList()) listener(connected)
    }

    fun addListener(listener: (Boolean) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (Boolean) -> Unit) {
        listeners.remove(listener)
    }
}
