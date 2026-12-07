// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Dedicated opt-in screen for `android.screen.unlock`: shows the risks, asks
 * for an explicit acknowledgement, then stores the lock-screen PIN/password
 * through [RemoteUnlockStore]. FLAG_SECURE keeps the entry out of screenshots
 * (including `desktop.screenshot`) and the recents thumbnail.
 */
class RemoteUnlockActivity : Activity() {
    private lateinit var store: RemoteUnlockStore
    private lateinit var stateText: TextView
    private lateinit var enableForm: LinearLayout
    private lateinit var disableButton: Button
    private lateinit var accept: CheckBox
    private lateinit var typeGroup: RadioGroup
    private lateinit var secretInput: EditText
    private lateinit var confirmInput: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        store = RemoteUnlockStore(this)
        setContentView(buildLayout())
        render()
    }

    override fun onPause() {
        super.onPause()
        clearInputs()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun buildLayout(): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(32))
        }
        column.addView(TextView(this).apply {
            setText(R.string.remote_unlock_title)
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
        })
        column.addView(TextView(this).apply {
            setText(R.string.remote_unlock_intro)
            setPadding(0, dp(8), 0, dp(8))
        })
        stateText = TextView(this).apply {
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, dp(12))
        }
        column.addView(stateText)

        column.addView(TextView(this).apply {
            setText(R.string.remote_unlock_risks_title)
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.rgb(0xC6, 0x28, 0x28))
        })
        column.addView(TextView(this).apply {
            setText(R.string.remote_unlock_risks)
            setPadding(0, dp(8), 0, dp(12))
        })

        disableButton = Button(this).apply {
            setText(R.string.remote_unlock_disable)
            isAllCaps = false
            setOnClickListener {
                store.disable()
                Toast.makeText(this@RemoteUnlockActivity, R.string.remote_unlock_disabled_toast, Toast.LENGTH_LONG).show()
                render()
            }
        }
        column.addView(disableButton)

        enableForm = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        accept = CheckBox(this).apply { setText(R.string.remote_unlock_accept) }
        enableForm.addView(accept)
        typeGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            addView(RadioButton(this@RemoteUnlockActivity).apply {
                id = View.generateViewId()
                setText(R.string.remote_unlock_type_pin)
                tag = UnlockSecretType.PIN
            })
            addView(RadioButton(this@RemoteUnlockActivity).apply {
                id = View.generateViewId()
                setText(R.string.remote_unlock_type_password)
                tag = UnlockSecretType.PASSWORD
            })
            setOnCheckedChangeListener { _, _ -> applyInputType() }
        }
        enableForm.addView(typeGroup)
        secretInput = EditText(this).apply { setHint(R.string.remote_unlock_secret_hint) }
        confirmInput = EditText(this).apply { setHint(R.string.remote_unlock_confirm_hint) }
        enableForm.addView(secretInput)
        enableForm.addView(confirmInput)
        enableForm.addView(Button(this).apply {
            setText(R.string.remote_unlock_enable)
            isAllCaps = false
            setOnClickListener { enable() }
        })
        column.addView(enableForm)
        (typeGroup.getChildAt(0) as RadioButton).isChecked = true

        return ScrollView(this).apply {
            addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
    }

    private fun selectedType(): UnlockSecretType =
        typeGroup.findViewById<RadioButton>(typeGroup.checkedRadioButtonId)?.tag as? UnlockSecretType
            ?: UnlockSecretType.PIN

    private fun applyInputType() {
        val type = when (selectedType()) {
            UnlockSecretType.PIN -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            UnlockSecretType.PASSWORD -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        for (input in listOf(secretInput, confirmInput)) {
            input.inputType = type
            input.typeface = Typeface.DEFAULT
        }
    }

    private fun render() {
        val type = store.storedType()
        if (store.isEnabled() && type != null) {
            val label = getString(
                if (type == UnlockSecretType.PIN) R.string.remote_unlock_type_pin else R.string.remote_unlock_type_password,
            )
            stateText.text = getString(R.string.remote_unlock_state_on, label)
            stateText.setTextColor(Color.rgb(0xC6, 0x28, 0x28))
            disableButton.visibility = View.VISIBLE
            enableForm.visibility = View.GONE
        } else {
            stateText.setText(R.string.remote_unlock_state_off)
            stateText.setTextColor(secretInput.currentTextColor)
            disableButton.visibility = View.GONE
            enableForm.visibility = View.VISIBLE
        }
        accept.isChecked = false
        clearInputs()
    }

    private fun clearInputs() {
        secretInput.text.clear()
        confirmInput.text.clear()
    }

    private fun enable() {
        if (!accept.isChecked) {
            Toast.makeText(this, R.string.remote_unlock_need_accept, Toast.LENGTH_LONG).show()
            return
        }
        val type = selectedType()
        val secret = secretInput.text.toString()
        val problem = UnlockSecretRules.validate(type, secret, confirmInput.text.toString())
        if (problem != null) {
            Toast.makeText(this, problem, Toast.LENGTH_LONG).show()
            return
        }
        val chars = secret.toCharArray()
        try {
            store.enable(type, chars)
            Toast.makeText(this, R.string.remote_unlock_enabled_toast, Toast.LENGTH_LONG).show()
        } catch (error: Exception) {
            Toast.makeText(this, getString(R.string.remote_unlock_error, error.javaClass.simpleName), Toast.LENGTH_LONG).show()
        } finally {
            chars.fill('\u0000')
            render()
        }
    }
}
