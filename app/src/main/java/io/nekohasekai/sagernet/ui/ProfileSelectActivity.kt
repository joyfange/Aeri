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

package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.os.Bundle
import androidx.core.content.IntentCompat
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.widget.AeriWidget
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher

class ProfileSelectActivity : ThemedActivity(R.layout.layout_empty),
    ConfigurationFragment.SelectCallback {

    companion object {
        const val EXTRA_SELECTED = "selected"
        const val EXTRA_PROFILE_ID = "id"

        /**
         * round 53: pick the node to use instead of returning one: it becomes the selected node and
         * a running service reloads with it (the home widget's 切换 button)
         */
        const val EXTRA_SWITCH = "switch"

        /**
         * round 53: TileService.ACTION_QS_TILE_PREFERENCES (API 24), sent through the
         * TilePreferences alias in the manifest when the quick settings tile is long-pressed
         */
        const val ACTION_QS_TILE_PREFERENCES = "android.service.quicksettings.action.QS_TILE_PREFERENCES"
    }

    private val switchMode
        get() = intent?.action == ACTION_QS_TILE_PREFERENCES || intent?.getBooleanExtra(EXTRA_SWITCH, false) == true

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent) // round 53: singleTask, so a later 切换 switches instead of returning
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val selected = IntentCompat.getParcelableExtra(intent, EXTRA_SELECTED, ProxyEntity::class.java)

        supportFragmentManager.beginTransaction()
            .replace(
                R.id.fragment_holder,
                ConfigurationFragment(true, selected, R.string.select_profile)
            )
            .commitAllowingStateLoss()
    }

    override fun returnProfile(profileId: Long) {
        if (switchMode) {
            // round 53: as SwitchActivity does (the notification's 切换)
            runOnDefaultDispatcher {
                val lastProxy = DataStore.selectedProxy
                if (lastProxy != profileId) {
                    DataStore.selectedProxy = profileId
                    ProfileManager.postUpdate(lastProxy)
                    ProfileManager.postUpdate(profileId)
                    onMainDispatcher {
                        SagerNet.reloadService()
                    }
                    // round 53: the home widget shows the new node
                    AeriWidget.requestUpdate(app)
                }
            }
            finish()
            return
        }
        setResult(RESULT_OK, Intent().apply {
            putExtra(EXTRA_PROFILE_ID, profileId)
        })
        finish()
    }

}