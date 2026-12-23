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

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ui.appearance.Appearance
import io.nekohasekai.sagernet.ui.appearance.BuiltinSkins
import io.nekohasekai.sagernet.ui.appearance.Skin
import io.nekohasekai.sagernet.ui.appearance.SkinImages
import io.nekohasekai.sagernet.ui.appearance.SkinImportException
import io.nekohasekai.sagernet.ui.appearance.SkinManager
import io.nekohasekai.sagernet.ui.appearance.SkinPreviewColors
import io.nekohasekai.sagernet.ui.appearance.SkinPreviewView
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import io.nekohasekai.sagernet.widget.MaterialAlertDialogBuilder

/**
 * Round 31: the 皮肤 page (opened from the 皮肤 row of the settings, SettingsFragment.openPage): a
 * preview of the current look, the built-in skins, the user's skins and import / save.
 *
 * Applying a skin writes its settings and recreates the activity (SkinManager.apply), as every other
 * appearance change does; this page is restored after the recreation. The fine tuning stays on the
 * 外观自定义 / 动态背景 pages; any change there turns the current look into 自定义 here.
 */
class SkinGalleryFragment : Fragment() {

    private lateinit var content: LinearLayout
    /**
     * id of the skin whose export file is being written (CreateDocument result); Round 32: kept in the
     * saved state, so a rotation while the file picker is open does not lose the export
     */
    private var pendingExportId: String? = null

    /** Round 32: what the page shows, read off the main thread; rebuilt only when it changed */
    private class GalleryState(
        val signature: String,
        val current: Skin?,
        val currentLook: Skin,
        val currentBackground: Appearance.BackgroundType,
        val userSkins: List<Skin>,
    )

    private var shownSignature: String? = null
    private var loading: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingExportId = savedInstanceState?.getString(STATE_PENDING_EXPORT)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingExportId?.let { outState.putString(STATE_PENDING_EXPORT, it) }
    }

    private fun skinById(id: String): Skin? = BuiltinSkins.byId(id) ?: SkinManager.listUserSkins().firstOrNull { it.id == id }

    private val importFile = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@registerForActivityResult
        val context = requireContext().applicationContext
        runOnDefaultDispatcher {
            val result: Result<Skin> = try {
                val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                    // read one byte past the limit, so that a larger file is refused instead of cut
                    val buffer = ByteArray(SkinManager.MAX_PACKAGE_BYTES + 1)
                    var total = 0
                    while (total < buffer.size) {
                        val read = input.read(buffer, total, buffer.size - total)
                        if (read < 0) break
                        total += read
                    }
                    buffer.copyOf(total)
                } ?: ByteArray(0)
                SkinManager.importFile(bytes, context.getString(R.string.skin_imported_name))
            } catch (e: Exception) {
                Logs.w(e)
                Result.failure<Skin>(e)
            }
            onMainDispatcher { if (isAdded) finishImport(result) }
        }
    }

    private val exportJson = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        writeExport(uri)
    }

    /** Round 32: a skin with a background image is exported as a .exskin package */
    private val exportPackage = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        writeExport(uri)
    }

    private fun writeExport(uri: android.net.Uri?) {
        val id = pendingExportId
        pendingExportId = null
        if (uri == null || id == null) return
        val context = context ?: return
        val app = context.applicationContext
        runOnDefaultDispatcher {
            val failure: String? = try {
                val skin = skinById(id) ?: error("skin not found")
                val bytes = SkinManager.exportFile(context, skin)
                app.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("cannot open the file")
                null
            } catch (e: Exception) {
                Logs.w(e)
                e.message ?: e.javaClass.simpleName
            }
            onMainDispatcher {
                Toast.makeText(
                    app,
                    if (failure == null) app.getString(R.string.skin_exported) else app.getString(R.string.skin_export_failed, failure),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val context = requireContext()
        content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(16))
        }
        val scroll = NestedScrollView(context).apply {
            isFillViewport = true
            clipToPadding = false
            addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.updatePadding(left = bars.left, right = bars.right, bottom = bars.bottom + dp(108))
            insets
        }
        return scroll
    }

    override fun onResume() {
        super.onResume()
        rebuild()
    }

    override fun onDestroyView() {
        loading?.cancel()
        loading = null
        shownSignature = null
        super.onDestroyView()
    }

    // ------------------------------------------------------------------ layout

    /**
     * Round 32: reads the skins and generates every preview's colors (and image thumbnails) off the
     * main thread, then lays the page out, only when something it shows changed.
     */
    private fun rebuild(force: Boolean = false) {
        val context = context ?: return
        loading?.cancel()
        loading = runOnDefaultDispatcher {
            val current = SkinManager.currentSkin()
            val userSkins = SkinManager.listUserSkins()
            val look = SkinManager.captureCurrent("", current?.id ?: "")
            val background = Appearance.activeBackground()
            val signature = buildString {
                append(current?.id).append('|').append(look.toJson()).append('|').append(background.name)
                userSkins.forEach { append('|').append(it.toJson()) }
            }
            if (!force && signature == shownSignature) return@runOnDefaultDispatcher
            for (skin in BuiltinSkins.all + userSkins + look) {
                if (!isActive) return@runOnDefaultDispatcher
                try {
                    SkinPreviewColors.of(context, skin)
                    if (skin.backgroundImage.isNotEmpty()) SkinImages.thumbnail(skin.backgroundImage)
                } catch (e: Exception) {
                    Logs.w(e)
                }
            }
            val state = GalleryState(signature, current, look, background, userSkins)
            onMainDispatcher {
                if (isAdded && view != null) {
                    shownSignature = state.signature
                    show(state)
                }
            }
        }
    }

    private fun show(state: GalleryState) {
        val context = context ?: return
        content.removeAllViews()
        val current = state.current
        val userSkins = state.userSkins

        // 1. the current look
        val currentName = current?.let { SkinManager.displayName(context, it) } ?: getString(R.string.skin_custom)
        content.addView(header(getString(R.string.skin_current_look, currentName), top = false))
        content.addView(card(context).apply {
            addView(SkinPreviewView(context).apply {
                bind(state.currentLook, state.currentBackground)
                contentDescription = getString(R.string.skin_current_look, currentName)
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(200)))
        }, matchWrap())
        if (current == null) content.addView(note(getString(R.string.skin_current_custom_hint)))

        // 2. built-in skins
        content.addView(header(getString(R.string.skin_section_builtin)))
        addGrid(BuiltinSkins.all, current, user = false)

        // 3. my skins
        content.addView(header(getString(R.string.skin_section_mine)))
        if (userSkins.isEmpty()) {
            content.addView(note(getString(R.string.skin_mine_empty)))
        } else {
            addGrid(userSkins, current, user = true)
        }

        // 4. save / import
        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        actions.addView(button(R.string.skin_save_current_short, R.drawable.ic_round_add) { saveCurrent() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
        actions.addView(button(R.string.skin_import, R.drawable.ic_round_download) { showImport() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(6) })
        content.addView(actions, matchWrap().apply { topMargin = dp(20) })
    }

    private fun addGrid(skins: List<Skin>, current: Skin?, user: Boolean) {
        val context = requireContext()
        var row: LinearLayout? = null
        skins.forEachIndexed { index, skin ->
            if (index % 2 == 0) {
                val newRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                content.addView(newRow, matchWrap().apply { topMargin = if (index == 0) 0 else dp(12) })
                row = newRow
            }
            row!!.addView(skinCard(skin, skin.id == current?.id, user),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (index % 2 == 0) marginEnd = dp(6) else marginStart = dp(6)
                })
        }
        // keep the last card of an odd row half wide
        if (skins.size % 2 == 1) {
            row?.addView(View(context), LinearLayout.LayoutParams(0, 0, 1f).apply { marginStart = dp(6) })
        }
    }

    private fun skinCard(skin: Skin, selected: Boolean, user: Boolean): View {
        val context = requireContext()
        val name = SkinManager.displayName(context, skin)
        val primary = context.getColorAttr(androidx.appcompat.R.attr.colorPrimary)
        return card(context).apply {
            isClickable = true
            isFocusable = true
            contentDescription = name
            if (selected) {
                strokeColor = primary
                strokeWidth = dp(2)
            }
            val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            column.addView(SkinPreviewView(context).apply { bind(skin) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(150)))
            val line = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(8), dp(10))
            }
            line.addView(TextView(context).apply {
                text = name
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(context.getColorAttr(com.google.android.material.R.attr.colorOnSurface))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (selected) {
                line.addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_round_check)
                    setColorFilter(primary)
                }, LinearLayout.LayoutParams(dp(20), dp(20)))
            }
            column.addView(line, matchWrap())
            limitationNote(skin)?.let { column.addView(note(it).apply { setPadding(dp(12), 0, dp(12), dp(10)) }) }
            addView(column)

            setOnClickListener {
                Appearance.haptic(it)
                if (!selected) SkinManager.apply(skin, activity)
            }
            // round 32: built-in skins can be exported too (apply / export)
            setOnLongClickListener {
                Appearance.haptic(it)
                if (user) showUserMenu(it, skin) else showBuiltinMenu(it, skin)
                true
            }
        }
    }

    /** what a skin can not do on this device (before Android 12) */
    private fun limitationNote(skin: Skin): String? {
        if (Appearance.schemeSupported) return null
        return when {
            skin.dynamicColor -> getString(R.string.skin_dynamic_needs_12)
            skin.customColor != 0 || skin.paletteStyle != Appearance.PaletteStyle.TonalSpot.name ||
                Skin.contrastValue(skin.contrast) != 0.0 -> getString(R.string.skin_seed_needs_12)
            else -> null
        }
    }

    // ------------------------------------------------------------------ actions

    private fun showBuiltinMenu(anchor: View, skin: Skin) {
        val popup = PopupMenu(requireContext(), anchor)
        popup.menu.add(0, 1, 0, R.string.skin_action_apply)
        popup.menu.add(0, 3, 1, R.string.skin_action_export)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> SkinManager.apply(skin, activity)
                3 -> showExport(skin)
            }
            true
        }
        popup.show()
    }

    private fun showUserMenu(anchor: View, skin: Skin) {
        val popup = PopupMenu(requireContext(), anchor)
        popup.menu.add(0, 1, 0, R.string.skin_action_apply)
        popup.menu.add(0, 2, 1, R.string.skin_action_rename)
        popup.menu.add(0, 3, 2, R.string.skin_action_export)
        popup.menu.add(0, 4, 3, R.string.skin_action_delete)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> SkinManager.apply(skin, activity)
                2 -> askName(skin.name) { name ->
                    SkinManager.renameUserSkin(skin, name)
                    rebuild(force = true)
                }
                3 -> showExport(skin)
                4 -> MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.skin_action_delete)
                    .setMessage(getString(R.string.skin_delete_confirm, skin.name))
                    .setPositiveButton(R.string.skin_action_delete) { _, _ ->
                        SkinManager.deleteUserSkin(skin.id)
                        rebuild(force = true)
                    }
                    .setNegativeButton(R.string.ui_cancel, null)
                    .show()
            }
            true
        }
        popup.show()
    }

    private fun saveCurrent() {
        val count = SkinManager.listUserSkins().size
        if (count >= SkinManager.MAX_USER_SKINS) {
            toast(getString(R.string.skin_error_too_many, SkinManager.MAX_USER_SKINS))
            return
        }
        askName(getString(R.string.skin_default_name, count + 1)) { name ->
            val skin = SkinManager.captureCurrent(SkinManager.cleanName(name, getString(R.string.skin_default_name, count + 1)))
            try {
                SkinManager.saveUserSkin(skin)
                // the look is now this skin
                io.nekohasekai.sagernet.database.DataStore.uiCurrentSkinId = skin.id
                toast(getString(R.string.skin_saved, skin.name))
            } catch (e: SkinImportException) {
                toast(e.message(requireContext()))
            } catch (e: Exception) {
                Logs.w(e)
                toast(e.message ?: e.javaClass.simpleName)
            }
            rebuild(force = true)
        }
    }

    private fun askName(initial: String, onName: (String) -> Unit) {
        val context = requireContext()
        val input = EditText(context).apply {
            setText(initial)
            setSelection(text.length)
            inputType = InputType.TYPE_CLASS_TEXT
            maxLines = 1
            filters = arrayOf(InputFilter.LengthFilter(SkinManager.MAX_NAME_LENGTH))
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.skin_name_title)
            .setView(FrameLayout(context).apply {
                setPadding(dp(20), dp(8), dp(20), 0)
                addView(input)
            })
            .setPositiveButton(R.string.ui_save) { _, _ -> onName(input.text.toString()) }
            .setNegativeButton(R.string.ui_cancel, null)
            .show()
    }

    private fun showExport(skin: Skin) {
        val context = requireContext()
        val name = SkinManager.displayName(context, skin)
        val code = SkinManager.exportCode(context, skin)
        val withImage = SkinManager.exportsPackage(skin)
        val view = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            if (withImage) addView(note(getString(R.string.skin_code_no_image)).apply { setPadding(0, 0, 0, dp(8)) })
            addView(TextView(context).apply {
                text = code
                setTextIsSelectable(true)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = android.graphics.Typeface.MONOSPACE
            })
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(getString(R.string.skin_export_title, name))
            .setView(NestedScrollView(context).apply { addView(view) })
            .setPositiveButton(R.string.skin_export_copy) { _, _ ->
                val clipboard = ContextCompat.getSystemService(context, ClipboardManager::class.java)
                clipboard?.setPrimaryClip(ClipData.newPlainText("Exclave skin", code))
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) toast(getString(R.string.skin_copied))
            }
            .setNeutralButton(R.string.skin_export_file) { _, _ ->
                pendingExportId = skin.id
                try {
                    if (withImage) exportPackage.launch(fileName(name, "exskin"))
                    else exportJson.launch(fileName(name, "exskin.json"))
                } catch (e: Exception) {
                    Logs.w(e)
                    pendingExportId = null
                    toast(getString(R.string.skin_export_failed, e.message ?: e.javaClass.simpleName))
                }
            }
            .setNegativeButton(R.string.ui_cancel, null)
            .show()
    }

    /** a file name made of the skin's name, only letters, digits and a few safe characters */
    private fun fileName(name: String, extension: String): String {
        val safe = name.map { if (it.isLetterOrDigit() || it == '-' || it == '_') it else '_' }.joinToString("").trim('_')
        return "${safe.ifEmpty { "skin" }.take(SkinManager.MAX_NAME_LENGTH)}.$extension"
    }

    private fun showImport() {
        val context = requireContext()
        val input = EditText(context).apply {
            setHint(R.string.skin_import_code_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 3
            maxLines = 6
            filters = arrayOf(InputFilter.LengthFilter(SkinManager.MAX_CODE_LENGTH + 64))
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.skin_import)
            .setView(FrameLayout(context).apply {
                setPadding(dp(20), dp(8), dp(20), 0)
                addView(input)
            })
            .setPositiveButton(R.string.skin_import_paste) { _, _ ->
                finishImport(SkinManager.importCode(input.text.toString(), getString(R.string.skin_imported_name)))
            }
            .setNeutralButton(R.string.skin_import_file) { _, _ ->
                try {
                    importFile.launch("*/*")
                } catch (e: Exception) {
                    Logs.w(e)
                    toast(getString(R.string.skin_import_failed, e.message ?: e.javaClass.simpleName))
                }
            }
            .setNegativeButton(R.string.ui_cancel, null)
            .show()
    }

    /** saves an imported skin as a user skin and applies it, or says why it was refused */
    private fun finishImport(result: Result<Skin>) {
        val context = context ?: return
        result.onSuccess { skin ->
            // round 32: importing the same skin again applies the one already there
            SkinManager.findDuplicate(skin)?.let { existing ->
                toast(getString(R.string.skin_exists, SkinManager.displayName(context, existing)))
                SkinManager.apply(existing, activity)
                return
            }
            try {
                SkinManager.saveUserSkin(skin)
            } catch (e: SkinImportException) {
                toast(getString(R.string.skin_import_failed, e.message(context)))
                return
            } catch (e: Exception) {
                Logs.w(e)
                toast(getString(R.string.skin_import_failed, e.message ?: e.javaClass.simpleName))
                return
            }
            toast(getString(R.string.skin_imported, skin.name))
            SkinManager.apply(skin, activity)
        }.onFailure { e ->
            val message = if (e is SkinImportException) e.message(context) else getString(R.string.skin_error_format)
            toast(getString(R.string.skin_import_failed, message))
        }
    }

    // ------------------------------------------------------------------ views

    private fun card(context: Context) = MaterialCardView(context).apply {
        radius = dp(18).toFloat()
        cardElevation = 0f
        strokeWidth = 0
        setCardBackgroundColor(
            Appearance.cardColor(context, context.getColorAttr(com.google.android.material.R.attr.colorSurfaceContainer))
        )
        preventCornerOverlap = true
    }

    private fun header(text: String, top: Boolean = true) = TextView(requireContext()).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setTextColor(context.getColorAttr(androidx.appcompat.R.attr.colorPrimary))
        setPadding(dp(4), if (top) dp(24) else dp(8), dp(4), dp(10))
    }

    private fun note(text: String) = TextView(requireContext()).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
        setPadding(dp(4), dp(8), dp(4), 0)
    }

    private fun button(textRes: Int, iconRes: Int, onClick: () -> Unit) =
        MaterialButton(requireContext(), null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            setText(textRes)
            setIconResource(iconRes)
            setOnClickListener {
                Appearance.haptic(it)
                onClick()
            }
        }

    private fun matchWrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()

    companion object {
        private const val STATE_PENDING_EXPORT = "pendingExport"
    }

    private fun toast(text: String) {
        val context = context ?: return
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    }
}
