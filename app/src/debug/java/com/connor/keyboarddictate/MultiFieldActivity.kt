package com.connor.keyboarddictate

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Debug-only e2e harness (never in the release APK): a Gmail-compose-like
 * stack; From, To, Subject, Body; for the wrong-field insertion repro
 * (dictation landing in the field above the focused one). Three variants
 * select what the rows actually are, selected with
 * `am start ... --es variant a|b|c`:
 *
 *  - a (control): all four rows are plain EditTexts. Dictation must land in
 *    the focused Body; proves focus targeting works when every field is
 *    a11y-editable.
 *  - b (opaque body): From/To are inert labels, Subject is a prefilled
 *    EditText, and the Body is a focused custom editor that is opaque to
 *    accessibility (not editable, no text actions); the shape of a
 *    rich-text editor that keeps its own IME connection. Focus is in the
 *    Body while the first a11y-editable field on screen is Subject, which
 *    is exactly the recorded Gmail failure shape.
 *  - c (editable ancestor): like b, but the opaque editor lives INSIDE an
 *    editable EditText wrapper; focus on the child, editable ancestor -
 *    the shape where the right insertion target is reachable upward.
 *
 * Body starts focused with the caret drawn, mirroring a compose screen
 * whose cursor is already in the body; the scenario taps the Body before
 * dictating regardless.
 */
class MultiFieldActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val variant = intent?.getStringExtra("variant") ?: "a"

        val pad = dp(16)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            // Dark compose surface (Gmail dark): the posture screenshots must
            // keep the status-bar icons legible (e2e checklist).
            setBackgroundColor(Color.parseColor("#141414"))
        }
        // targetSdk 35 draws edge to edge; pad the top by the real inset so
        // the From row never runs under the status bar.
        root.setOnApplyWindowInsetsListener { v, insets ->
            val top = insets.getInsets(android.view.WindowInsets.Type.statusBars()).top
            v.setPadding(pad, pad + top, pad, pad)
            insets
        }

        val from: View
        val to: View
        when (variant) {
            "a" -> {
                from = editText(
                    text = "From Connor Rhodes <person@example.com>",
                    singleLine = true,
                ).apply { id = R.id.harness_from }
                to = editText(text = "To DHL eCommerce", singleLine = true)
                    .apply { id = R.id.harness_to }
            }
            else -> {
                from = label("From  Connor Rhodes <person@example.com>")
                    .apply { id = R.id.harness_from }
                to = label("To  ⊕ DHL eCommerce ×")
                    .apply { id = R.id.harness_to }
            }
        }
        root.addView(from, rowParams(bottom = dp(12)))
        root.addView(to, rowParams(bottom = dp(12)))

        val subject = editText(
            text = "Re: DHL eCommerce Tracking Status Update",
            singleLine = true,
        ).apply { id = R.id.harness_subject }
        root.addView(subject, rowParams(bottom = dp(12)))

        val body: View = when (variant) {
            "a", "c" -> {
                val field = editText(text = "", singleLine = false)
                    .apply { id = R.id.harness_body }
                if (variant == "c") {
                    // Focus lands on the opaque child on top; the editable
                    // EditText wrapper beneath it is the real target.
                    val editor = OpaqueEditor(this).apply {
                        id = R.id.harness_body_editor
                    }
                    val wrapper = android.widget.FrameLayout(this)
                    wrapper.addView(
                        field,
                        android.widget.FrameLayout.LayoutParams(
                            android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                            android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                        ),
                    )
                    wrapper.addView(
                        editor,
                        android.widget.FrameLayout.LayoutParams(
                            android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                            android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                        ),
                    )
                    wrapper
                } else {
                    field
                }
            }
            else -> OpaqueEditor(this).apply {
                id = R.id.harness_body_editor
            }
        }
        root.addView(
            body,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f,
            ).apply { setMargins(0, 0, 0, dp(12)) },
        )

        setContentView(root)

        // Mirror a compose screen opened with the cursor in the body.
        val focusTarget = if (variant == "c") {
            body.findViewById<OpaqueEditor>(R.id.harness_body_editor)
        } else {
            body
        }
        focusTarget.isFocusableInTouchMode = true
        focusTarget.post {
            focusTarget.requestFocus()
        }
    }

    private fun label(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        setTextColor(Color.parseColor("#E8E8E8"))
        // Inert like Gmail's collapsed From/To rows: not focusable, so they
        // never compete for input focus.
        isFocusable = false
        isClickable = false
    }

    private fun editText(text: String, singleLine: Boolean): EditText = EditText(this).apply {
        setText(text)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        setTextColor(Color.parseColor("#E8E8E8"))
        setHintTextColor(Color.parseColor("#9AA0A6"))
        inputType = if (singleLine) InputType.TYPE_CLASS_TEXT else InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE
        if (!singleLine) minLines = 6
    }

    /**
     * A text editor that only speaks IME: accepts focus and a keyboard
     * connection but presents no editability or text actions to
     * accessibility; how custom rich-text editors look to this service.
     * Draws a caret bar so screenshots show where the "cursor" is.
     */
    private class OpaqueEditor(context: Context) : View(context) {
        private val caret = Paint().apply {
            color = Color.parseColor("#8AB4F8")
            strokeWidth = dp(2).toFloat()
        }

        init {
            setBackgroundColor(Color.parseColor("#141414"))
            // Consume taps: a clickable, focusable-in-touch-mode view takes
            // input focus on touch, mirroring how a real custom editor
            // keeps the caret (and findFocus) on itself.
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = true
        }

        override fun onCheckIsTextEditor(): Boolean = true

        override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
            outAttrs.inputType = EditorInfo.TYPE_CLASS_TEXT
            outAttrs.imeOptions = EditorInfo.IME_ACTION_NONE
            return BaseInputConnection(this, false)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (isFocused) canvas.drawLine(dp(2).toFloat(), dp(4).toFloat(), dp(2).toFloat(), dp(28).toFloat(), caret)
        }

        private fun dp(v: Int): Int =
            (v * resources.displayMetrics.density).toInt()
    }

    private fun rowParams(bottom: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { setMargins(0, 0, 0, bottom) }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
