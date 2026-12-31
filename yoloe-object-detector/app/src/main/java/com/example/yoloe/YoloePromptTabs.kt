package com.example.yoloe

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.content.res.ColorStateList
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import java.io.File

/** Material-inspired prompt workspace. Saving prompts/references does not train the model. */
class YoloePromptTabs private constructor(
    private val activity: ComponentActivity, private val root: FrameLayout,
    private val detectorProvider: () -> YoloeNcnn?,
    private val onTrainingSelected: () -> Unit, private val onTestingSelected: () -> Unit
) {
    private val prefs = activity.getSharedPreferences("yoloe_prompt_workspace", 0)
    private lateinit var imagePicker: ActivityResultLauncher<String>
    private lateinit var promptInput: EditText
    private lateinit var promptScroll: ScrollView
    private lateinit var statusText: TextView
    private lateinit var labelText: TextView
    private lateinit var modelChips: ChipGroup
    private lateinit var promptList: LinearLayout
    private lateinit var trainingTab: TextView
    private lateinit var testingTab: TextView
    private var isTesting = false
    private val bg = Color.rgb(12,18,32)
    private val surface = Color.rgb(25,34,52)
    private val raised = Color.rgb(37,50,71)
    private val accent = Color.rgb(18,137,165)
    private val muted = Color.rgb(174,188,207)
    private val green = Color.rgb(110,231,183)

    companion object {
        fun install(activity: ComponentActivity, root: FrameLayout, detectorProvider: () -> YoloeNcnn?,
                    onTrainingSelected: () -> Unit, onTestingSelected: () -> Unit) =
            YoloePromptTabs(activity,root,detectorProvider,onTrainingSelected,onTestingSelected).also { it.mount() }
    }
    private fun dp(v:Int)=(v*activity.resources.displayMetrics.density).toInt()
    private fun shape(color:Int,radius:Int=16)=GradientDrawable().apply { setColor(color);cornerRadius=dp(radius).toFloat() }
    private fun label(s:String,size:Float=14f,bold:Boolean=false,color:Int=Color.WHITE)=TextView(activity).apply {
        text=s;textSize=size;setTextColor(color);if(bold)setTypeface(typeface,Typeface.BOLD)
        setPadding(dp(2),dp(4),dp(2),dp(4))
    }
    private fun card()=LinearLayout(activity).apply {
        orientation=LinearLayout.VERTICAL
        setPadding(dp(16),dp(14),dp(16),dp(14))
    }
    private fun cardShell(content: LinearLayout, color: Int = surface): MaterialCardView =
        MaterialCardView(activity).apply {
            radius=dp(20).toFloat()
            cardElevation=dp(2).toFloat()
            strokeWidth=dp(1)
            strokeColor=Color.rgb(49,64,85)
            setCardBackgroundColor(color)
            useCompatPadding=false
            addView(content)
        }
    private fun gap(parent:LinearLayout,h:Int=12){parent.addView(View(activity),LinearLayout.LayoutParams(1,dp(h)))}
    private fun action(s:String,primary:Boolean=true,click:()->Unit)=MaterialButton(activity).apply {
        text=s; textSize=14f; isAllCaps=false; setTextColor(Color.WHITE)
        setTypeface(typeface,Typeface.BOLD)
        cornerRadius=dp(14); insetTop=0; insetBottom=0; minHeight=dp(50)
        backgroundTintList=ColorStateList.valueOf(if(primary) accent else raised)
        setOnClickListener{click()}
    }

    private fun mount() {
        imagePicker=activity.registerForActivityResult(ActivityResultContracts.GetContent()){if(it!=null)saveVisualPrompt(it)}
        val content=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(16),dp(18),dp(20));setBackgroundColor(bg)}
        val scroll=ScrollView(activity).apply{isFillViewport=true;addView(content,ViewGroup.LayoutParams(-1,-2))}
        promptScroll = scroll
        root.addView(scroll,FrameLayout.LayoutParams(-1,-1))
        content.addView(label("YOLOE WORKSPACE",12f,true,green))
        content.addView(label("Prompt Studio",28f,true))
        content.addView(label("Create reusable prompt profiles and test classes supported by this model.",14f,false,muted))
        gap(content,16)

        val prompt=card()
        prompt.addView(label("TEXT PROMPT",12f,true,green))
        promptInput=EditText(activity).apply{
            hint="e.g. Aadhaar card front";setHintTextColor(muted);setTextColor(Color.WHITE);textSize=16f
            setSingleLine(true);setPadding(dp(14),dp(12),dp(14),dp(12));background=shape(raised,12)
        }
        gap(prompt,5);prompt.addView(promptInput,LinearLayout.LayoutParams(-1,dp(54)));gap(prompt,10)
        val actions=LinearLayout(activity).apply{orientation=LinearLayout.HORIZONTAL}
        actions.addView(action("Save prompt"){saveTextPrompt()},LinearLayout.LayoutParams(0,-2,1f))
        actions.addView(View(activity),LinearLayout.LayoutParams(dp(8),1))
        actions.addView(action("Use in Testing",false){useTextPrompt()},LinearLayout.LayoutParams(0,-2,1f))
        prompt.addView(actions);content.addView(prompt)

        gap(content)
        val visual=card()
        visual.addView(label("VISUAL REFERENCE",12f,true,green))
        visual.addView(label("Save a sample image to your local prompt library.",14f,false,muted));gap(visual,8)
        visual.addView(action("＋  Choose reference image"){imagePicker.launch("image/*")})
        gap(visual,5)
        visual.addView(label("Stored locally only. Live visual-prompt matching is not implemented in this NCNN build.",12f,false,muted))
        content.addView(cardShell(visual))

        gap(content)
        val model=card()
        model.addView(label("MODEL LABELS",12f,true,green))
        model.addView(label("Classes currently available for detection.",13f,false,muted))
        labelText=label("Checking bundled model…",13f)
        modelChips=ChipGroup(activity).apply {
            isSingleSelection=false
            chipSpacingHorizontal=dp(6)
            chipSpacingVertical=dp(5)
        }
        gap(model,5);model.addView(labelText);model.addView(modelChips)
        content.addView(cardShell(model))

        gap(content)
        val saved=card()
        saved.addView(label("SAVED PROMPTS",12f,true,green))
        saved.addView(label("Tap any item to load it into the editor.",13f,false,muted))
        promptList=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL};saved.addView(promptList)
        content.addView(cardShell(saved))

        gap(content)
        val note=card().apply{background=shape(Color.rgb(20,57,58),16)}
        statusText=label("Saving a prompt does not train YOLOE. New classes require a model export and APK rebuild.",12f,false,green)
        note.addView(statusText);content.addView(cardShell(note,Color.rgb(20,57,58)))

        val nav=LinearLayout(activity).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER;background=shape(Color.rgb(20,29,45),0);setPadding(dp(10),dp(7),dp(10),dp(7));elevation=dp(12).toFloat()}
        trainingTab=navItem("Prompt Studio"){showTraining(scroll)}
        testingTab=navItem("Live Testing"){showTesting(scroll)}
        nav.addView(trainingTab,LinearLayout.LayoutParams(0,dp(54),1f))
        nav.addView(testingTab,LinearLayout.LayoutParams(0,dp(54),1f))
        root.addView(nav,FrameLayout.LayoutParams(-1,dp(68),Gravity.BOTTOM))
        scroll.setPadding(0,0,0,dp(76))
        updateModelLabels();renderSavedPrompts();showTraining(scroll)
    }

    private fun navItem(s:String,click:()->Unit)=TextView(activity).apply{
        text=s;textSize=14f;gravity=Gravity.CENTER;setTypeface(typeface,Typeface.BOLD);setTextColor(Color.WHITE)
        background=shape(raised,16);isClickable=true;isFocusable=true;setOnClickListener{click()}
    }
    private fun updateNav(){trainingTab.background=shape(if(!isTesting)accent else raised,16);testingTab.background=shape(if(isTesting)accent else raised,16)}
    private fun updateModelLabels(){
        val labels=detectorProvider()?.classLabels.orEmpty()
        modelChips.removeAllViews()
        if(labels.isEmpty()) {
            labelText.text="Model not loaded. Check the bundled NCNN model."
            return
        }
        labelText.text="Tap a supported class to create its prompt."
        labels.forEach { className ->
            val chip=Chip(activity).apply {
                text=className
                isCheckable=false
                isClickable=true
                setTextColor(Color.WHITE)
                chipBackgroundColor=ColorStateList.valueOf(raised)
                setOnClickListener {
                    promptInput.setText(className)
                    promptInput.setSelection(className.length)
                }
            }
            modelChips.addView(chip)
        }
    }
    private fun savedTextPrompts()=(prefs.getStringSet("text_prompts",emptySet())?:emptySet()).toMutableSet()
    private fun saveTextPrompt(){
        val p=promptInput.text.toString().trim()
        if(p.isEmpty()){statusText.text="Enter a prompt before saving.";return}
        val items=savedTextPrompts();items.add(p);prefs.edit().putStringSet("text_prompts",items).apply();renderSavedPrompts()
        val match=detectorProvider()?.classLabels.orEmpty().any{it.equals(p,true)}
        statusText.text=if(match)"Saved. This class is available in the bundled model." else
            "Saved as a profile only. This class is not embedded in the model; export a model containing it and rebuild."
    }
    private fun useTextPrompt(){
        val p=promptInput.text.toString().trim()
        if(p.isEmpty()){statusText.text="Enter or choose a saved prompt first.";return}
        if(detectorProvider()?.setActiveTextPrompt(p)!=true){statusText.text="“$p” is not embedded in this model. A new YOLOE export is required.";return}
        prefs.edit().putString("active_text_prompt",p).apply();statusText.text="Active testing prompt: $p"
        showTesting(promptScroll)
    }
    private fun saveVisualPrompt(uri:Uri){
        try{
            val folder=File(activity.filesDir,"yoloe-visual-prompts");if(!folder.exists()&&!folder.mkdirs())error("Cannot create prompt folder")
            val file=File(folder,"visual-prompt-${System.currentTimeMillis()}.jpg")
            activity.contentResolver.openInputStream(uri)?.use{input->file.outputStream().use{input.copyTo(it)}}?:error("Cannot open image")
            prefs.edit().putString("visual_prompt_path",file.absolutePath).apply()
            statusText.text="Reference saved locally. Live visual matching is not active in this build."
            renderSavedPrompts();Toast.makeText(activity,"Reference image saved",Toast.LENGTH_SHORT).show()
        }catch(e:Exception){statusText.text="Could not save image: ${e.message?: "unknown error"}"}
    }
    private fun renderSavedPrompts(){
        promptList.removeAllViews();val items=savedTextPrompts().sorted()
        if(items.isEmpty())promptList.addView(label("No saved prompts yet.",13f,false,muted))
        items.forEach{p->
            val item=TextView(activity).apply{text="›   $p";textSize=14f;setTextColor(Color.WHITE);setPadding(dp(12),dp(12),dp(12),dp(12));background=shape(raised,12);isClickable=true;setOnClickListener{promptInput.setText(p);promptInput.setSelection(p.length)}}
            val lp=LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(7);promptList.addView(item,lp)
        }
        prefs.getString("visual_prompt_path",null)?.takeIf{it.isNotBlank()}?.let{promptList.addView(label("Image reference: ${File(it).name}",12f,false,muted))}
    }
    private fun showTraining(scroll:View){if(isTesting)onTrainingSelected();isTesting=false;scroll.visibility=View.VISIBLE;updateNav()}
    private fun showTesting(scroll:View){updateModelLabels();scroll.visibility=View.GONE;if(!isTesting)onTestingSelected();isTesting=true;updateNav()}
}