package com.sagot.quiz.net

import android.content.Context
import android.net.ConnectivityManager
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.net.InetSocketAddress
import java.net.Socket

/** The phone that joined a quiz. Talks to a [HostSession] over TCP and survives short signal drops. */
class PlayerClient(context: Context) {

    enum class Phase { IDLE, LOBBY, QUESTION, ANSWERED, FINAL, ENDED }
    enum class Link { CONNECTED, RECONNECTING, LOST }

    data class LiveQuestion(
        val index: Int,
        val total: Int,
        val text: String,
        val choices: List<String>,
        val limitSec: Int,
        /** SystemClock.elapsedRealtime() value when time runs out. */
        val deadline: Long
    )

    data class Result(
        val correct: Boolean,
        val timedOut: Boolean,
        val points: Int,
        val timeMs: Long,
        val score: Int,
        val place: Int,
        val players: Int,
        val correctIndex: Int = -1,
        /** true once the host closed the question (everyone answered or time ran out). */
        val closed: Boolean = false
    )

    data class Final(
        val place: Int,
        val players: Int,
        val score: Int,
        val correct: Int,
        val totalQuestions: Int,
        val top: List<Pair<String, Int>>
    )

    data class Ui(
        val phase: Phase = Phase.IDLE,
        val link: Link = Link.CONNECTED,
        val hostAddress: String = "",
        val quiz: String = "",
        val session: String = "",
        val nick: String = "",
        val lobbyCount: Int = 0,
        val qIndex: Int = 0,
        val qTotal: Int = 0,
        val question: LiveQuestion? = null,
        val selected: Int = -1,
        val result: Result? = null,
        val final: Final? = null
    )

    val state = MutableStateFlow(Ui())

    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeLock = Any()

    private var socket: Socket? = null
    private var writer: BufferedWriter? = null
    private var target: Triple<String, Int, String>? = null // host, port, session
    private var nick = ""
    private var token = ""
    private var leaving = false
    private var readerJob: Job? = null
    private var pingJob: Job? = null
    private var reconnectJob: Job? = null

    /**
     * Connects and joins. Returns null on success, otherwise an error code:
     * unreachable, session, taken, full, started, nick.
     */
    suspend fun join(host: String, port: Int, session: String, nick: String): String? =
        withContext(Dispatchers.IO) {
            teardown()
            leaving = false
            target = Triple(host, port, session)
            this@PlayerClient.nick = nick
            token = ""
            state.value = Ui(
                hostAddress = "$host:$port",
                session = session,
                nick = nick
            )
            bindWifi()
            open()
        }

    fun answer(choice: Int) {
        val s = state.value
        val q = s.question ?: return
        if (s.phase != Phase.QUESTION) return
        if (SystemClock.elapsedRealtime() > q.deadline + 500) return
        state.update { it.copy(phase = Phase.ANSWERED, selected = choice, result = null) }
        scope.launch {
            send(JSONObject().put("t", "answer").put("q", q.index).put("choice", choice))
        }
    }

    /** Manual retry after the link was lost. */
    fun retry() {
        if (state.value.link == Link.RECONNECTING) return
        leaving = false
        reconnectJob?.cancel()
        reconnectJob = scope.launch { reconnect() }
    }

    fun leave() {
        leaving = true
        reconnectJob?.cancel()
        state.value = Ui()
        scope.launch {
            send(JSONObject().put("t", "leave"))
            teardown()
            unbindWifi()
        }
    }

    // ------------------------------------------------------------------ connection

    private fun open(): String? {
        val (host, port, session) = target ?: return "unreachable"
        val s = Socket()
        try {
            s.connect(InetSocketAddress(host, port), 4000)
            s.tcpNoDelay = true
            s.soTimeout = 5000
            val w = s.getOutputStream().bufferedWriter()
            val r = s.getInputStream().bufferedReader()
            w.write(
                JSONObject().put("t", "join").put("nick", nick).put("session", session).put("token", token)
                    .toString() + "\n"
            )
            w.flush()

            val line = r.readLine()
            if (line == null) {
                s.close()
                return "unreachable"
            }
            val m = JSONObject(line)
            when (m.optString("t")) {
                "error" -> {
                    s.close()
                    return m.optString("code", "unreachable")
                }
                "joined" -> Unit
                else -> {
                    s.close()
                    return "unreachable"
                }
            }

            token = m.optString("token")
            s.soTimeout = 20_000
            synchronized(writeLock) {
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
                socket = s
                writer = w
            }
            state.update {
                it.copy(
                    link = Link.CONNECTED,
                    quiz = m.optString("quiz"),
                    session = session,
                    nick = m.optString("nick", nick),
                    lobbyCount = m.optInt("players"),
                    phase = if (it.phase == Phase.IDLE) Phase.LOBBY else it.phase
                )
            }
            startReader(s, r)
            return null
        } catch (_: Exception) {
            try {
                s.close()
            } catch (_: Exception) {
            }
            return "unreachable"
        }
    }

    private fun startReader(s: Socket, r: BufferedReader) {
        readerJob?.cancel()
        readerJob = scope.launch {
            try {
                while (true) {
                    val line = r.readLine() ?: break
                    handle(JSONObject(line))
                }
            } catch (_: Exception) {
            }
            if (socket === s) onDropped()
        }
        if (pingJob?.isActive != true) {
            pingJob = scope.launch {
                while (true) {
                    delay(5000)
                    send(JSONObject().put("t", "ping"))
                }
            }
        }
    }

    private fun onDropped() {
        val p = state.value.phase
        if (leaving || p == Phase.IDLE || p == Phase.FINAL || p == Phase.ENDED) return
        reconnectJob?.cancel()
        reconnectJob = scope.launch { reconnect() }
    }

    private suspend fun reconnect() {
        state.update { it.copy(link = Link.RECONNECTING) }
        for (attempt in 0 until 30) {
            if (leaving) return
            delay(2000)
            val err = open()
            if (err == null) return
            if (err != "unreachable") break // host answered but refused us: no point retrying
        }
        state.update { it.copy(link = Link.LOST) }
    }

    private fun teardown() {
        readerJob?.cancel()
        pingJob?.cancel()
        pingJob = null
        synchronized(writeLock) {
            try {
                socket?.close()
            } catch (_: Exception) {
            }
            socket = null
            writer = null
        }
    }

    private fun send(o: JSONObject) {
        try {
            synchronized(writeLock) {
                writer?.let {
                    it.write(o.toString() + "\n")
                    it.flush()
                }
            }
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------------ messages

    private fun handle(m: JSONObject) {
        when (m.optString("t")) {
            "lobby" -> state.update { it.copy(lobbyCount = m.optInt("players")) }

            "question" -> {
                val choicesJson = m.getJSONArray("choices")
                val choices = (0 until choicesJson.length()).map { choicesJson.getString(it) }
                val chosen = m.optInt("choice", -1)
                val q = LiveQuestion(
                    index = m.getInt("index"),
                    total = m.getInt("total"),
                    text = m.getString("text"),
                    choices = choices,
                    limitSec = m.getInt("limitSec"),
                    deadline = SystemClock.elapsedRealtime() + m.getLong("remainingMs")
                )
                state.update {
                    it.copy(
                        phase = if (chosen >= 0) Phase.ANSWERED else Phase.QUESTION,
                        question = q,
                        qIndex = q.index,
                        qTotal = q.total,
                        selected = chosen,
                        result = null
                    )
                }
            }

            "answered" -> state.update {
                it.copy(
                    phase = Phase.ANSWERED,
                    qIndex = m.optInt("index", it.qIndex),
                    qTotal = m.optInt("total", it.qTotal),
                    result = Result(
                        correct = m.optBoolean("correct"),
                        timedOut = false,
                        points = m.optInt("points"),
                        timeMs = m.optLong("timeMs"),
                        score = m.optInt("score"),
                        place = m.optInt("place"),
                        players = m.optInt("players")
                    )
                )
            }

            "closed" -> state.update {
                it.copy(
                    phase = Phase.ANSWERED,
                    qIndex = m.optInt("index", it.qIndex),
                    qTotal = m.optInt("total", it.qTotal),
                    selected = m.optInt("choice", -1),
                    result = Result(
                        correct = m.optBoolean("correct"),
                        timedOut = m.optBoolean("timedOut"),
                        points = m.optInt("points"),
                        timeMs = m.optLong("timeMs"),
                        score = m.optInt("score"),
                        place = m.optInt("place"),
                        players = m.optInt("players"),
                        correctIndex = m.optInt("correctIndex", -1),
                        closed = true
                    )
                )
            }

            "final" -> {
                val topJson = m.optJSONArray("top")
                val top = if (topJson == null) emptyList() else (0 until topJson.length()).map {
                    val o = topJson.getJSONObject(it)
                    o.getString("nick") to o.getInt("score")
                }
                state.update {
                    it.copy(
                        phase = Phase.FINAL,
                        final = Final(
                            place = m.optInt("place"),
                            players = m.optInt("players"),
                            score = m.optInt("score"),
                            correct = m.optInt("correct"),
                            totalQuestions = m.optInt("totalQuestions"),
                            top = top
                        )
                    )
                }
            }

            "ended" -> state.update { it.copy(phase = Phase.ENDED) }
        }
    }

    // ------------------------------------------------------------------ Wi-Fi binding

    /** Pins our traffic to Wi-Fi so a no-internet classroom network is not bypassed through mobile data. */
    private fun bindWifi() {
        try {
            val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            NetUtil.wifiNetwork(app)?.let { cm.bindProcessToNetwork(it) }
        } catch (_: Exception) {
        }
    }

    private fun unbindWifi() {
        try {
            val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.bindProcessToNetwork(null)
        } catch (_: Exception) {
        }
    }
}
