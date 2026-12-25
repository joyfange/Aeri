/******************************************************************************
 *                                                                            *
 * Copyright (C) 2026  Exclave contributors                                   *
 *                                                                            *
 * This program is free software: you can redistribute it and/or modify      *
 * it under the terms of the GNU General Public License as published by      *
 * the Free Software Foundation, either version 3 of the License, or         *
 *  (at your option) any later version.                                       *
 *                                                                            *
 ******************************************************************************/

package io.nekohasekai.sagernet.widget

import android.content.Context
import android.content.res.ColorStateList
import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.ColorUtils
import androidx.core.widget.doAfterTextChanged
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.databinding.LayoutTextInputBinding
import io.nekohasekai.sagernet.ktx.getColorAttr

/**
 * round 53: the confirm dialog of a destructive action. The confirm button is red ([Level.RED]);
 * the most destructive actions also wait 3 seconds before it can be pressed ([Level.COUNTDOWN]) or
 * need 确认 typed first ([Level.TYPE]).
 */
object DangerConfirm {

    enum class Level { RED, COUNTDOWN, TYPE }

    private const val COUNTDOWN_SECONDS = 3

    /** round 53: a new confirm dialog; [onConfirm] runs on the main thread */
    fun show(
        context: Context,
        title: CharSequence,
        message: CharSequence?,
        level: Level,
        onConfirm: () -> Unit,
    ): AlertDialog {
        val input = if (level == Level.TYPE) LayoutTextInputBinding.inflate(LayoutInflater.from(context)) else null
        val dialog = MaterialAlertDialogBuilder(context)
            .setIcon(R.drawable.ic_baseline_warning_24)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok) { _, _ -> onConfirm() }
            .setNegativeButton(android.R.string.cancel, null)
            .apply { if (input != null) setView(input.root) }
            .show()
        arm(dialog, level, input)
        return dialog
    }

    /**
     * round 53: makes the positive button of a shown [dialog] red and, for [Level.COUNTDOWN] and
     * [Level.TYPE] ([input] is the typing field then), keeps it disabled until the wait is over or
     * the word is typed. [canConfirm] is an extra condition of the caller; call the returned
     * function when it may have changed.
     */
    fun arm(
        dialog: AlertDialog,
        level: Level,
        input: LayoutTextInputBinding? = null,
        canConfirm: () -> Boolean = { true },
    ): () -> Unit {
        val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE) ?: return {}
        val context = dialog.context
        val error = context.getColorAttr(androidx.appcompat.R.attr.colorError)
        button.setTextColor(
            ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(ColorUtils.setAlphaComponent(error, 97), error),
            )
        )
        val label = button.text
        var waited = level != Level.COUNTDOWN
        var typed = level != Level.TYPE || input == null
        val refresh = { button.isEnabled = waited && typed && canConfirm() }

        if (level == Level.TYPE && input != null) {
            val word = context.getString(R.string.danger_confirm_word)
            input.textLayout.hint = context.getString(R.string.danger_type_hint, word)
            input.textInput.doAfterTextChanged {
                val text = it?.toString()?.trim() ?: ""
                // the word of the app's language, or 确认 itself
                typed = text.equals(word, ignoreCase = true) || text == "确认"
                refresh()
            }
        }
        if (level == Level.COUNTDOWN) {
            var left = COUNTDOWN_SECONDS
            val tick = object : Runnable {
                override fun run() {
                    if (!dialog.isShowing) return
                    if (left <= 0) {
                        button.text = label
                        waited = true
                        refresh()
                        return
                    }
                    button.text = context.getString(R.string.danger_countdown, label, left)
                    left--
                    button.postDelayed(this, 1000L)
                }
            }
            tick.run()
        }
        refresh()
        return refresh
    }

}
