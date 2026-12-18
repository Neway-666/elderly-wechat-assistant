package com.example.elderlyassistant

import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatButton
import androidx.core.content.ContextCompat

/**
 * 前后测问卷界面：一次只显示一题（大字号 + 大按钮 + 语音朗读），
 * 共 15 题（操作信心 5 题 + GSES 10 题），答完显示分数、提交上传云端。
 */
class QuestionnaireActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_STAGE = "stage"   // "pre" / "post"
    }

    private lateinit var stage: String
    private val questions = Survey.ALL
    private val answers = IntArray(Survey.ALL.size)
    private var index = 0

    private lateinit var progressView: TextView
    private lateinit var questionView: TextView
    private lateinit var optionsBox: LinearLayout
    private lateinit var questionBox: View
    private lateinit var resultBox: View
    private lateinit var resultText: TextView
    private lateinit var btnSubmit: AppCompatButton

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        stage = intent.getStringExtra(EXTRA_STAGE) ?: "pre"
        setContentView(R.layout.activity_questionnaire)
        GuideManager.initTts(this)

        findViewById<TextView>(R.id.surveyTitle).text = Survey.stageName(stage)
        progressView = findViewById(R.id.surveyProgress)
        questionView = findViewById(R.id.surveyQuestion)
        optionsBox = findViewById(R.id.surveyOptions)
        questionBox = findViewById(R.id.surveyQuestionBox)
        resultBox = findViewById(R.id.surveyResultBox)
        resultText = findViewById(R.id.surveyResultText)
        btnSubmit = findViewById(R.id.btnSurveySubmit)

        findViewById<View>(R.id.btnSurveyClose).setOnClickListener { finish() }
        findViewById<View>(R.id.btnSurveyPrev).setOnClickListener {
            if (index > 0) {
                index--
                render()
            }
        }
        findViewById<View>(R.id.btnSurveyFinish).setOnClickListener { finish() }
        btnSubmit.setOnClickListener { submit() }

        render()
    }

    private fun render() {
        questionBox.visibility = View.VISIBLE
        resultBox.visibility = View.GONE
        val q = questions[index]
        progressView.text = "第 ${index + 1} / ${questions.size} 题"
        questionView.text = q.text
        // 朗读题目，方便看不清的老人
        GuideManager.speak(q.text)

        optionsBox.removeAllViews()
        val density = resources.displayMetrics.density
        q.options.forEach { opt ->
            val b = AppCompatButton(this).apply {
                text = opt.text
                textSize = 18f
                isAllCaps = false
                setTextColor(0xFF33443A.toInt())
                background = ContextCompat.getDrawable(this@QuestionnaireActivity, R.drawable.bg_btn_white)
                setOnClickListener {
                    answers[index] = opt.score
                    if (index < questions.size - 1) {
                        index++
                        render()
                    } else {
                        showResult()
                    }
                }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (60 * density).toInt()
            ).apply { bottomMargin = (10 * density).toInt() }
            optionsBox.addView(b, lp)
        }
    }

    private fun showResult() {
        questionBox.visibility = View.GONE
        resultBox.visibility = View.VISIBLE
        val cTotal = (0 until Survey.CONFIDENCE.size).sumOf { answers[it] }
        val gTotal = (Survey.CONFIDENCE.size until answers.size).sumOf { answers[it] }
        resultText.text =
            "操作信心：$cTotal / ${Survey.CONFIDENCE_MAX} 分（5 题）\n" +
            "自我效能感 GSES：$gTotal / ${Survey.GSES_MAX} 分（10 题）\n" +
            "点击「提交并保存」后，子女端可以看到这次结果。"
        GuideManager.speak("问卷完成，操作信心 $cTotal 分，自我效能 $gTotal 分")
        btnSubmit.isEnabled = true
    }

    private fun submit() {
        val cTotal = (0 until Survey.CONFIDENCE.size).sumOf { answers[it] }
        val gTotal = (Survey.CONFIDENCE.size until answers.size).sumOf { answers[it] }
        val result = Survey.Result(stage, cTotal, gTotal, answers.toList(), System.currentTimeMillis())
        Survey.saveLocal(this, result)
        if (Backend.isBound) {
            Backend.pushSurvey(stage, cTotal, gTotal, answers.toList())
            Toast.makeText(this, "已保存并上传", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "已保存到本地（未绑定云同步）", Toast.LENGTH_SHORT).show()
        }
        GuideManager.speak("已提交，谢谢您")
        btnSubmit.isEnabled = false
        btnSubmit.text = "已提交"
    }
}
