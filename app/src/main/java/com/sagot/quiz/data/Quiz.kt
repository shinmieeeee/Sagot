package com.sagot.quiz.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class Question(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val choices: List<String>,
    val correct: Int,
    val timeSec: Int = 20
)

data class Quiz(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val questions: List<Question>
) {
    val secondsPerQuestion: Int get() = questions.firstOrNull()?.timeSec ?: 20
}

/** Quizzes are stored on the phone as JSON in SharedPreferences. */
class QuizRepository(context: Context) {
    private val prefs = context.getSharedPreferences("sagot_quizzes", Context.MODE_PRIVATE)

    fun load(): List<Quiz> {
        val raw = prefs.getString(KEY, null)
        if (raw == null) {
            val seed = seedQuizzes()
            save(seed)
            return seed
        }
        return try {
            parse(raw)
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun save(list: List<Quiz>) {
        prefs.edit().putString(KEY, toJson(list)).apply()
    }

    private fun toJson(list: List<Quiz>): String {
        val arr = JSONArray()
        list.forEach { quiz ->
            val qs = JSONArray()
            quiz.questions.forEach { q ->
                qs.put(
                    JSONObject()
                        .put("id", q.id)
                        .put("text", q.text)
                        .put("choices", JSONArray(q.choices))
                        .put("correct", q.correct)
                        .put("time", q.timeSec)
                )
            }
            arr.put(JSONObject().put("id", quiz.id).put("title", quiz.title).put("questions", qs))
        }
        return arr.toString()
    }

    private fun parse(raw: String): List<Quiz> {
        val arr = JSONArray(raw)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val qa = o.getJSONArray("questions")
            Quiz(
                id = o.getString("id"),
                title = o.getString("title"),
                questions = (0 until qa.length()).map { j ->
                    val q = qa.getJSONObject(j)
                    val ca = q.getJSONArray("choices")
                    Question(
                        id = q.getString("id"),
                        text = q.getString("text"),
                        choices = (0 until ca.length()).map { ca.getString(it) },
                        correct = q.getInt("correct"),
                        timeSec = q.getInt("time")
                    )
                }
            )
        }
    }

    private fun seedQuizzes(): List<Quiz> = listOf(
        Quiz(
            title = "Mobile Computing Review",
            questions = listOf(
                Question(text = "Which protocol keeps a two-way connection open between a host and its players?", choices = listOf("WebSocket", "FTP", "SMTP", "ICMP"), correct = 0),
                Question(text = "Which address range is private and common on classroom networks?", choices = listOf("8.8.8.8", "192.168.0.0/16", "1.1.1.1", "224.0.0.1"), correct = 1),
                Question(text = "Which Android component keeps work running with a visible notification?", choices = listOf("Content provider", "Fragment", "Foreground service", "Broadcast receiver"), correct = 2),
                Question(text = "Which hardware does a QR scanner rely on?", choices = listOf("Barometer", "Gyroscope", "Magnetometer", "Camera image sensor"), correct = 3),
                Question(text = "Which toolkit builds Android UI declaratively in Kotlin?", choices = listOf("Swing", "Jetpack Compose", "Tkinter", "WinForms"), correct = 1)
            )
        ),
        Quiz(
            title = "Wireless Networks Basics",
            questions = listOf(
                Question(text = "Which Wi-Fi band generally has the longer range but lower speed?", choices = listOf("2.4 GHz", "5 GHz", "6 GHz", "60 GHz"), correct = 0, timeSec = 30),
                Question(text = "What does an SSID identify?", choices = listOf("Battery level", "Wi-Fi network name", "Phone number", "App version"), correct = 1, timeSec = 30),
                Question(text = "Which service hands out IP addresses automatically on a LAN?", choices = listOf("Firewall", "DNS server", "Modem", "DHCP server"), correct = 3, timeSec = 30),
                Question(text = "What lets a phone share its mobile connection with other devices?", choices = listOf("Roaming", "Beamforming", "Tethering", "NFC tap"), correct = 2, timeSec = 30)
            )
        ),
        Quiz(
            title = "Group 3 Paper Check",
            questions = listOf(
                Question(text = "What should a good thesis statement do?", choices = listOf("State the paper's main argument", "List every source", "Repeat the title", "Only summarize the conclusion"), correct = 0),
                Question(text = "Which section describes how the study was carried out?", choices = listOf("Abstract", "Methodology", "References", "Appendix"), correct = 1),
                Question(text = "What is plagiarism?", choices = listOf("Using someone's work without credit", "Citing sources properly", "Paraphrasing with a citation", "Quoting with quotation marks"), correct = 0)
            )
        )
    )

    private companion object {
        const val KEY = "quizzes"
    }
}
