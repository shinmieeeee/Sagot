package com.sagot.quiz.net

import android.net.Uri
import android.os.SystemClock
import com.sagot.quiz.data.Quiz
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

/**
 * The phone that hosts the quiz. Runs a tiny TCP server (newline-delimited JSON)
 * and owns the whole game state: lobby, questions, scoring, leaderboard.
 */
class HostSession(val quiz: Quiz, val sessionId: String) {

    enum class Phase { LOBBY, QUESTION, REVEAL, LEADERBOARD, FINISHED }

    data class PlayerRow(
        val nick: String,
        val connected: Boolean,
        val rejoined: Boolean,
        val score: Int,
        val correct: Int,
        val timeMs: Long,
        val answeredCurrent: Boolean
    )

    data class Ui(
        val phase: Phase = Phase.LOBBY,
        val players: List<PlayerRow> = emptyList(),
        val qIndex: Int = -1,
        val remainingMs: Long = 0,
        val answered: Int = 0,
        val running: Boolean = false
    ) {
        /** Players ranked by score, then by total response time (faster wins). */
        val ranked: List<PlayerRow>
            get() = players.sortedWith(
                compareByDescending<PlayerRow> { it.score }.thenBy { it.timeMs }.thenBy { it.nick.lowercase() }
            )
    }

    val ui = MutableStateFlow(Ui())
    var port: Int = 0
        private set

    private class P(val nick: String, val token: String) {
        var conn: Conn? = null
        var rejoined = false
        var score = 0
        var correct = 0
        var timeMs = 0L
        var choice = -1
        var qPoints = 0
        var qTimeMs = 0L
        var qCorrect = false
    }

    private inner class Conn(val socket: Socket) {
        private val out = socket.getOutputStream().bufferedWriter()

        fun send(o: JSONObject) {
            try {
                synchronized(out) {
                    out.write(o.toString())
                    out.write("\n")
                    out.flush()
                }
            } catch (_: Exception) {
                close()
            }
        }

        fun close() {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var server: ServerSocket? = null
    private val players = LinkedHashMap<String, P>()
    private var phase = Phase.LOBBY
    private var qIndex = -1
    private var qStart = 0L
    private var timerJob: Job? = null

    /** Payload encoded in the QR code. */
    fun qrPayload(address: String): String =
        "sagot://join?h=$address&p=$port&s=$sessionId&q=${Uri.encode(quiz.title)}"

    /** Starts listening. Returns false if no port could be opened. */
    fun start(): Boolean {
        for (candidate in PORTS) {
            try {
                server = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(candidate))
                }
                port = candidate
                break
            } catch (_: Exception) {
                server = null
            }
        }
        val srv = server ?: return false
        publish()
        scope.launch {
            while (isActive) {
                val s = try {
                    srv.accept()
                } catch (_: Exception) {
                    break
                }
                launch { handle(s) }
            }
        }
        return true
    }

    // ------------------------------------------------------------------ connections

    private fun handle(s: Socket) {
        val conn = Conn(s)
        var player: P? = null
        try {
            s.soTimeout = 20_000
            s.tcpNoDelay = true
            val reader = s.getInputStream().bufferedReader()
            while (true) {
                val line = reader.readLine() ?: break
                val m = JSONObject(line)
                when (m.optString("t")) {
                    "join" -> if (player == null) {
                        player = onJoin(conn, m)
                        if (player == null) break
                    }
                    "answer" -> player?.let { onAnswer(it, m.optInt("q", -1), m.optInt("choice", -1)) }
                    "ping" -> conn.send(obj("pong"))
                    "leave" -> {
                        player?.let { detach(it, conn, removeIfLobby = true) }
                        player = null
                        break
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            player?.let { detach(it, conn, removeIfLobby = false) }
            conn.close()
        }
    }

    private fun onJoin(conn: Conn, m: JSONObject): P? =
        synchronized(lock) {
            if (m.optString("session") != sessionId) {
                conn.send(obj("error", "code" to "session"))
                return null
            }
            val nick = m.optString("nick").trim().take(16)
            if (nick.isEmpty()) {
                conn.send(obj("error", "code" to "nick"))
                return null
            }
            val key = nick.lowercase()
            val token = m.optString("token")
            val existing = players[key]
            val p: P
            val rejoin: Boolean
            if (existing != null) {
                if (existing.conn != null && existing.token != token) {
                    conn.send(obj("error", "code" to "taken"))
                    return null
                }
                existing.conn?.close() // takeover of a half-dead connection
                existing.conn = conn
                existing.rejoined = true
                p = existing
                rejoin = true
            } else {
                if (phase != Phase.LOBBY) {
                    conn.send(obj("error", "code" to "started"))
                    return null
                }
                if (players.size >= MAX_PLAYERS) {
                    conn.send(obj("error", "code" to "full"))
                    return null
                }
                p = P(nick, UUID.randomUUID().toString().take(8))
                p.conn = conn
                players[key] = p
                rejoin = false
            }

            conn.send(
                obj(
                    "joined",
                    "nick" to p.nick,
                    "token" to p.token,
                    "quiz" to quiz.title,
                    "session" to sessionId,
                    "players" to players.size,
                    "rejoined" to rejoin
                )
            )
            broadcast(obj("lobby", "players" to players.size))

            if (rejoin) {
                when (phase) {
                    Phase.QUESTION -> conn.send(questionMsg(p))
                    Phase.REVEAL, Phase.LEADERBOARD -> conn.send(closedMsg(p, rankedPlayers()))
                    Phase.FINISHED -> conn.send(finalMsg(p, rankedPlayers()))
                    Phase.LOBBY -> Unit
                }
            }
            publish()
            p
        }

    private fun detach(p: P, conn: Conn, removeIfLobby: Boolean) {
        synchronized(lock) {
            if (p.conn === conn) p.conn = null
            if (removeIfLobby && phase == Phase.LOBBY && p.conn == null) {
                players.remove(p.nick.lowercase())
                broadcast(obj("lobby", "players" to players.size))
            }
            publish()
            if (phase == Phase.QUESTION) checkAllAnswered()
        }
    }

    // ------------------------------------------------------------------ game flow (called from the UI)

    fun startQuiz() = nextQuestion()

    fun nextQuestion() {
        synchronized(lock) {
            if (phase == Phase.FINISHED) return
            if (qIndex + 1 >= quiz.questions.size) {
                finishLocked()
                return
            }
            qIndex++
            phase = Phase.QUESTION
            qStart = SystemClock.elapsedRealtime()
            players.values.forEach {
                it.choice = -1
                it.qPoints = 0
                it.qTimeMs = 0
                it.qCorrect = false
            }
            players.values.forEach { p -> p.conn?.send(questionMsg(p)) }
            publish()

            val idx = qIndex
            val limit = quiz.questions[idx].timeSec * 1000L
            timerJob?.cancel()
            timerJob = scope.launch {
                while (isActive) {
                    val left = limit - (SystemClock.elapsedRealtime() - qStart)
                    if (left <= 0) break
                    delay(minOf(left, 200L))
                    synchronized(lock) { if (phase == Phase.QUESTION && qIndex == idx) publish() }
                }
                closeQuestion(idx)
            }
        }
    }

    fun closeQuestionNow() = closeQuestion(qIndex)

    fun showLeaderboard() {
        synchronized(lock) {
            if (phase == Phase.REVEAL) {
                phase = Phase.LEADERBOARD
                publish()
            }
        }
    }

    fun finish() {
        synchronized(lock) { finishLocked() }
    }

    /** Ends the session and tells everybody. */
    fun cancel() {
        synchronized(lock) { broadcast(obj("ended")) }
        stop()
    }

    fun stop() {
        synchronized(lock) {
            timerJob?.cancel()
            players.values.forEach { it.conn?.close() }
            try {
                server?.close()
            } catch (_: Exception) {
            }
            server = null
            ui.value = ui.value.copy(running = false)
        }
        scope.cancel()
    }

    // ------------------------------------------------------------------ internals

    private fun closeQuestion(idx: Int) {
        synchronized(lock) {
            if (phase != Phase.QUESTION || idx != qIndex) return
            timerJob?.cancel()
            phase = Phase.REVEAL
            val ranking = rankedPlayers()
            players.values.forEach { p -> p.conn?.send(closedMsg(p, ranking)) }
            publish()
        }
    }

    private fun finishLocked() {
        timerJob?.cancel()
        phase = Phase.FINISHED
        val ranking = rankedPlayers()
        players.values.forEach { p -> p.conn?.send(finalMsg(p, ranking)) }
        publish()
    }

    private fun checkAllAnswered() {
        val active = players.values.filter { it.conn != null }
        if (active.isNotEmpty() && active.all { it.choice >= 0 }) closeQuestion(qIndex)
    }

    private fun onAnswer(p: P, q: Int, choice: Int) {
        synchronized(lock) {
            if (phase != Phase.QUESTION || q != qIndex || p.choice >= 0) return
            val question = quiz.questions[qIndex]
            if (choice !in question.choices.indices) return

            val limit = question.timeSec * 1000L
            val elapsed = (SystemClock.elapsedRealtime() - qStart).coerceIn(0L, limit)
            p.choice = choice
            p.qTimeMs = elapsed
            p.qCorrect = choice == question.correct
            p.qPoints = if (p.qCorrect) (1000 * (1.0 - 0.5 * elapsed / limit)).roundToInt() else 0
            p.score += p.qPoints
            if (p.qCorrect) p.correct++
            p.timeMs += elapsed

            val ranking = rankedPlayers()
            p.conn?.send(
                obj(
                    "answered",
                    "correct" to p.qCorrect,
                    "points" to p.qPoints,
                    "timeMs" to p.qTimeMs,
                    "score" to p.score,
                    "place" to ranking.indexOf(p) + 1,
                    "players" to players.size,
                    "index" to qIndex,
                    "total" to quiz.questions.size
                )
            )
            publish()
            checkAllAnswered()
        }
    }

    private fun rankedPlayers(): List<P> =
        players.values.sortedWith(compareByDescending<P> { it.score }.thenBy { it.timeMs }.thenBy { it.nick.lowercase() })

    private fun broadcast(o: JSONObject) {
        players.values.forEach { it.conn?.send(o) }
    }

    private fun questionMsg(p: P): JSONObject {
        val q = quiz.questions[qIndex]
        val left = (q.timeSec * 1000L - (SystemClock.elapsedRealtime() - qStart)).coerceAtLeast(0L)
        return obj(
            "question",
            "index" to qIndex,
            "total" to quiz.questions.size,
            "text" to q.text,
            "choices" to JSONArray(q.choices),
            "limitSec" to q.timeSec,
            "remainingMs" to left,
            "choice" to p.choice
        )
    }

    private fun closedMsg(p: P, ranking: List<P>): JSONObject = obj(
        "closed",
        "index" to qIndex,
        "total" to quiz.questions.size,
        "correctIndex" to quiz.questions[qIndex].correct,
        "choice" to p.choice,
        "timedOut" to (p.choice < 0),
        "correct" to p.qCorrect,
        "points" to p.qPoints,
        "timeMs" to p.qTimeMs,
        "score" to p.score,
        "place" to ranking.indexOf(p) + 1,
        "players" to players.size
    )

    private fun finalMsg(p: P, ranking: List<P>): JSONObject {
        val top = JSONArray()
        ranking.take(3).forEach { top.put(JSONObject().put("nick", it.nick).put("score", it.score)) }
        return obj(
            "final",
            "place" to ranking.indexOf(p) + 1,
            "players" to players.size,
            "score" to p.score,
            "correct" to p.correct,
            "totalQuestions" to quiz.questions.size,
            "top" to top
        )
    }

    private fun publish() {
        val q = qIndex
        val rows = players.values.map {
            PlayerRow(
                nick = it.nick,
                connected = it.conn != null,
                rejoined = it.rejoined,
                score = it.score,
                correct = it.correct,
                timeMs = it.timeMs,
                answeredCurrent = it.choice >= 0
            )
        }
        val left = if (phase == Phase.QUESTION && q in quiz.questions.indices) {
            (quiz.questions[q].timeSec * 1000L - (SystemClock.elapsedRealtime() - qStart)).coerceAtLeast(0L)
        } else 0L
        ui.value = Ui(
            phase = phase,
            players = rows,
            qIndex = q,
            remainingMs = left,
            answered = if (phase == Phase.LOBBY) 0 else rows.count { it.answeredCurrent },
            running = server != null
        )
    }

    /** CSV of the final standings, ready to be saved by the host. */
    fun csv(): String = buildString {
        append("Rank,Nickname,Score,Correct answers,Total questions,Total response time (s)\n")
        synchronized(lock) {
            rankedPlayers().forEachIndexed { i, p ->
                append("${i + 1},${esc(p.nick)},${p.score},${p.correct},${quiz.questions.size},")
                append(String.format(Locale.US, "%.1f", p.timeMs / 1000.0))
                append("\n")
            }
        }
    }

    private fun esc(s: String): String {
        var v = s
        if (v.isNotEmpty() && v[0] in "=+-@") v = "'$v" // avoid spreadsheet formula injection
        return "\"" + v.replace("\"", "\"\"") + "\""
    }

    private fun obj(t: String, vararg pairs: Pair<String, Any?>): JSONObject {
        val o = JSONObject().put("t", t)
        pairs.forEach { (k, v) -> o.put(k, v) }
        return o
    }

    companion object {
        const val MAX_PLAYERS = 20
        val PORTS = intArrayOf(8080, 8081, 8082, 8090)
    }
}
