package com.example.zigface

import android.graphics.Color
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import java.io.File

/**
 * Prompt setup + live test tabs for the offline YOLOE camera screen.
 *
 * Text prompts can be selected at runtime only when their exact label is already
 * embedded in the exported NCNN model. New text labels require a new model export.
 * Visual examples are stored locally for dataset/profile preparation; this
 * NCNN build does not yet execute visual-prompt embeddings at inference time.
 */
class YoloePromptTabs private constructor(
    private val activity: ComponentActivity,
    private val root: FrameLayout,
    private val detectorProvider: () -> YoloeNcnn?,
    private val onTrainingSelected: () -> Unit,
    private val onTestingSelected: () -> Unit
) {
    private val prefs = activity.getSharedPreferences("yoloe_prompt_workspace", 0)
    private lateinit var imagePicker: ActivityResultLauncher<String>
    private lateinit var trainingPanel: LinearLayout
    private lateinit var promptInput: EditText
    private lateinit var statusText: TextView
    private lateinit var labelText: TextView
    private lateinit var promptList: LinearLayout
    private lateinit var promptScroll: ScrollView
    private var selectedVisualPrompt: File? = null
    private var isTesting = false

    companion object {
        fun install(
            activity: ComponentActivity,
            root: FrameLayout,
            detectorProvider: () -> YoloeNcnn?,
            onTrainingSelected: () -> Unit,
            onTestingSelected: () -> Unit
        ): YoloePromptTabs {
            return YoloePromptTabs(
                activity, root, detectorProvider, onTrainingSelected, onTestingSelected
            ).also { it.mount() }
        }
    }

    private fun dp(value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()

    private fun text(value: String, size: Float = 14f, bold: Boolean = false): TextView {
        return TextView(activity).apply {
            text = value
            textSize = size
            setTextColor(Color.WHITE)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(4), dp(6), dp(4), dp(6))
        }
    }

    private fun button(value: String, onClick: () -> Unit): Button {
        return Button(activity).apply {
            text = value
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(20, 116, 144))
            setOnClickListener { onClick() }
        }
    }

    private fun mount() {
        imagePicker = activity.registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) saveVisualPrompt(uri)
        }

        trainingPanel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(17, 24, 39))
            setPadding(dp(18), dp(16), dp(18), dp(92))
        }

        val scroll = ScrollView(activity)
        promptScroll = scroll
        scroll.addView(trainingPanel, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        trainingPanel.addView(text("OBJECT PROMPT LAB", 21f, true))
        trainingPanel.addView(text(
            "Prepare a text prompt or save a visual reference, then switch to Testing."
        ))
        trainingPanel.addView(text("TEXT PROMPT", 13f, true))

        promptInput = EditText(activity).apply {
            hint = "Example: Aadhaar card front"
            setHintTextColor(Color.LTGRAY)
            setTextColor(Color.WHITE)
            textSize = 16f
            setSingleLine(true)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setBackgroundColor(Color.rgb(38, 50, 66))
        }
        trainingPanel.addView(promptInput, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(54)
        ))

        trainingPanel.addView(button("Save text prompt") { saveTextPrompt() })
        trainingPanel.addView(button("Use selected text prompt in Testing") { useTextPrompt() })
        trainingPanel.addView(text("VISUAL PROMPT", 13f, true))
        trainingPanel.addView(button("Choose reference image") {
            imagePicker.launch("image/*")
        })
        trainingPanel.addView(text(
            "Visual reference storage is enabled. Live visual-prompt matching is not part of this NCNN build yet.",
            12f
        ))

        trainingPanel.addView(text("LABELS IN THIS APK", 13f, true))
        labelText = text("Loading model labels…", 12f)
        trainingPanel.addView(labelText)

        trainingPanel.addView(text("SAVED PROMPTS", 13f, true))
        promptList = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        trainingPanel.addView(promptList)

        statusText = text(
            "Text prompts work immediately only when they match a label embedded in the current model.",
            12f
        )
        statusText.setTextColor(Color.rgb(134, 239, 172))
        trainingPanel.addView(statusText)

        val panelParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
        root.addView(scroll, panelParams)

        val tabs = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.rgb(9, 15, 25))
        }
        val trainingTab = button("TRAINING") { showTraining(scroll) }
        val testingTab = button("TESTING") { showTesting(scroll) }
        tabs.addView(trainingTab, LinearLayout.LayoutParams(0, dp(60), 1f))
        tabs.addView(testingTab, LinearLayout.LayoutParams(0, dp(60), 1f))
        root.addView(tabs, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            dp(60),
            Gravity.BOTTOM
        ))

        updateModelLabels()
        renderSavedPrompts()
        showTraining(scroll)
    }

    private fun updateModelLabels() {
        val labels = detectorProvider()?.classLabels.orEmpty()
        labelText.text = if (labels.isEmpty()) {
            "Model not loaded. Check the bundled NCNN model."
        } else {
            labels.joinToString("\n") { "• $it" }
        }
    }

    private fun savedTextPrompts(): MutableSet<String> =
        (prefs.getStringSet("text_prompts", emptySet()) ?: emptySet()).toMutableSet()

    private fun saveTextPrompt() {
        val prompt = promptInput.text.toString().trim()
        if (prompt.isEmpty()) {
            statusText.text = "Enter a text prompt first."
            return
        }
        val prompts = savedTextPrompts()
        prompts.add(prompt)
        prefs.edit().putStringSet("text_prompts", prompts).apply()
        val matches = detectorProvider()?.classLabels.orEmpty().any {
            it.equals(prompt, ignoreCase = true)
        }
        renderSavedPrompts()
        statusText.text = if (matches) {
            "Saved. This prompt exists in the bundled model and can be tested now."
        } else {
            "Saved as a prompt profile. This label is not embedded in this APK; export a new YOLOE model and rebuild to detect it."
        }
    }

    private fun useTextPrompt() {
        val prompt = promptInput.text.toString().trim()
        if (prompt.isEmpty()) {
            statusText.text = "Enter or select a saved text prompt first."
            return
        }
        val detector = detectorProvider()
        if (detector?.setActiveTextPrompt(prompt) != true) {
            statusText.text =
                "‘$prompt’ is not in this model. Build a new prompt-specific NCNN model before testing it."
            return
        }
        prefs.edit().putString("active_text_prompt", prompt).apply()
        statusText.text = "Testing only: $prompt"
        if (!isTesting) onTestingSelected()
        isTesting = true
        // The camera view and its live YOLOE bounding-box overlay are now visible.
        promptScroll.visibility = View.GONE
    }

    private fun saveVisualPrompt(uri: Uri) {
        try {
            val folder = File(activity.filesDir, "yoloe-visual-prompts")
            if (!folder.exists() && !folder.mkdirs()) {
                throw IllegalStateException("Cannot create visual prompt folder")
            }
            val target = File(folder, "visual-prompt-${System.currentTimeMillis()}.jpg")
            val input = activity.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Cannot open selected image")
            input.use { source ->
                target.outputStream().use { output -> source.copyTo(output) }
            }
            selectedVisualPrompt = target
            prefs.edit().putString("visual_prompt_path", target.absolutePath).apply()
            statusText.text =
                "Visual example saved locally. This build does not yet use visual embeddings for live detection."
            Toast.makeText(activity, "Visual reference saved", Toast.LENGTH_SHORT).show()
        } catch (error: Exception) {
            statusText.text = "Could not save image: ${error.message ?: "unknown error"}"
        }
    }

    private fun renderSavedPrompts() {
        promptList.removeAllViews()
        val prompts = savedTextPrompts().sorted()
        if (prompts.isEmpty()) {
            promptList.addView(text("No text prompts saved yet.", 12f))
        } else {
            prompts.forEach { prompt ->
                val item = text("• $prompt", 13f)
                item.setOnClickListener { promptInput.setText(prompt) }
                promptList.addView(item)
            }
        }
        val visual = prefs.getString("visual_prompt_path", null)
        if (!visual.isNullOrBlank()) {
            promptList.addView(text("• Visual example: ${File(visual).name}", 12f))
        }
    }

    private fun showTraining(scroll: View) {
        if (isTesting) onTrainingSelected()
        isTesting = false
        scroll.visibility = View.VISIBLE
    }

    private fun showTesting(scroll: View) {
        updateModelLabels()
        scroll.visibility = View.GONE
        if (!isTesting) onTestingSelected()
        isTesting = true
    }
}
