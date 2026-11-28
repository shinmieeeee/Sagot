package com.sagot.quiz.net

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import com.sagot.quiz.R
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
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

class HostSession(
    private val context: Context,
    val quiz: Quiz,
    val sessionId: String
) {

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
        val ranked: List<PlayerRow>
            get() = players.sortedWith(
                compareByDescending<PlayerRow> { it.score }.thenBy { it.timeMs }
                    .thenBy { it.nick.lowercase() }
            )
    }

    val ui = MutableStateFlow(Ui())
    var port: Int = 0
        private set

    private val logoPngBytes: ByteArray by lazy {
        try {
            val bmp = BitmapFactory.decodeResource(context.resources, R.drawable.sagot_logo)
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        } catch (_: Exception) {
            ByteArray(0)
        }
    }

    private class P(val nick: String, val token: String) {
        var conn: Conn? = null
        var isWeb = false
        var lastSeenMs = SystemClock.elapsedRealtime()
        var rejoined = false
        var score = 0
        var correct = 0
        var timeMs = 0L
        var choice = -1
        var qPoints = 0
        var qTimeMs = 0L
        var qCorrect = false

        fun isOnline(now: Long): Boolean =
            conn != null || (isWeb && (now - lastSeenMs) < 8000L)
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

    fun qrPayload(address: String): String =
        "http://$address:$port/?s=$sessionId"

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

    // ------------------------------------------------------------------ connections (HTTP + TCP)

    private fun handle(s: Socket) {
        try {
            s.soTimeout = 15_000
            s.tcpNoDelay = true
            val rawIn = BufferedInputStream(s.getInputStream())
            rawIn.mark(16)
            val prefix = ByteArray(5)
            val n = rawIn.read(prefix)
            if (n <= 0) {
                s.close()
                return
            }
            rawIn.reset()
            val head = String(prefix, 0, n, StandardCharsets.US_ASCII)
            if (head.startsWith("GET ") || head.startsWith("POST ") || head.startsWith("HEAD ")) {
                handleHttp(s, rawIn)
            } else {
                handleTcp(s, rawIn)
            }
        } catch (_: Exception) {
            try {
                s.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun handleHttp(s: Socket, rawIn: BufferedInputStream) {
        try {
            val requestLine = readAsciiLine(rawIn) ?: return
            val parts = requestLine.split(" ")
            val method = parts.getOrElse(0) { "GET" }
            val path = parts.getOrElse(1) { "/" }

            var contentLength = 0
            while (true) {
                val header = readAsciiLine(rawIn) ?: break
                if (header.isEmpty()) break
                if (header.lowercase().startsWith("content-length:")) {
                    contentLength = header.substringAfter(":").trim().toIntOrNull() ?: 0
                }
            }

            if (path.startsWith("/favicon.ico")) {
                writeHttp(s, 204, "text/plain", "")
                return
            }

            if (path.startsWith("/logo.png")) {
                writeHttpBytes(s, 200, "image/png", logoPngBytes)
                return
            }

            val query = path.substringAfter("?", "")
            val params = query.split("&").mapNotNull {
                val kv = it.split("=", limit = 2)
                if (kv.size == 2) kv[0] to Uri.decode(kv[1]) else null
            }.toMap()

            when {
                path.startsWith("/api/join") -> {
                    val res = handleWebJoin(
                        session = params["s"].orEmpty(),
                        rawNick = params["nick"].orEmpty(),
                        token = params["token"].orEmpty()
                    )
                    writeHttp(s, 200, "application/json; charset=utf-8", res.toString())
                }

                path.startsWith("/api/answer") -> {
                    val res = handleWebAnswer(
                        nick = params["nick"].orEmpty(),
                        token = params["token"].orEmpty(),
                        q = params["q"]?.toIntOrNull() ?: -1,
                        choice = params["choice"]?.toIntOrNull() ?: -1
                    )
                    writeHttp(s, 200, "application/json; charset=utf-8", res.toString())
                }

                path.startsWith("/api/state") -> {
                    val res = handleWebState(params["nick"].orEmpty(), params["token"].orEmpty())
                    writeHttp(s, 200, "application/json; charset=utf-8", res.toString())
                }

                else -> {
                    if (method == "POST" && contentLength > 0) {
                        val skipBytes = ByteArray(contentLength.coerceIn(0, 16_384))
                        rawIn.read(skipBytes)
                    }
                    writeHttp(s, 200, "text/html; charset=utf-8", WEB_HTML)
                }
            }
        } finally {
            try {
                s.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun handleWebJoin(session: String, rawNick: String, token: String): JSONObject =
        synchronized(lock) {
            if (session.isNotEmpty() && session != sessionId) return obj(
                "error",
                "code" to "session"
            )
            val nick = rawNick.trim().take(16)
            if (nick.isEmpty()) return obj("error", "code" to "nick")
            val key = nick.lowercase()
            val existing = players[key]
            val p: P
            val rejoin: Boolean
            if (existing != null) {
                if (existing.isOnline(SystemClock.elapsedRealtime()) && existing.token != token) {
                    return obj("error", "code" to "taken")
                }
                existing.conn?.close()
                existing.conn = null
                existing.isWeb = true
                existing.lastSeenMs = SystemClock.elapsedRealtime()
                existing.rejoined = true
                p = existing
                rejoin = true
            } else {
                if (phase != Phase.LOBBY) return obj("error", "code" to "started")
                if (players.size >= MAX_PLAYERS) return obj("error", "code" to "full")
                p = P(nick, UUID.randomUUID().toString().take(8)).apply {
                    isWeb = true
                    lastSeenMs = SystemClock.elapsedRealtime()
                }
                players[key] = p
                rejoin = false
            }
            broadcast(obj("lobby", "players" to players.size))
            publish()
            return obj(
                "joined",
                "nick" to p.nick,
                "token" to p.token,
                "quiz" to quiz.title,
                "session" to sessionId,
                "players" to players.size,
                "rejoined" to rejoin
            )
        }

    private fun handleWebAnswer(nick: String, token: String, q: Int, choice: Int): JSONObject {
        val p = synchronized(lock) {
            val found = players[nick.trim().lowercase()]
            if (found != null && found.token == token) {
                found.lastSeenMs = SystemClock.elapsedRealtime()
                found
            } else null
        } ?: return obj("error", "code" to "auth")
        onAnswer(p, q, choice)
        return handleWebState(p.nick, p.token)
    }

    private fun handleWebState(nick: String, token: String): JSONObject =
        synchronized(lock) {
            if (server == null) return obj("ended")
            val p = players[nick.trim().lowercase()]
            if (p == null || p.token != token) {
                return obj(
                    "lobby_info",
                    "quiz" to quiz.title,
                    "session" to sessionId,
                    "players" to players.size
                )
            }
            p.isWeb = true
            p.lastSeenMs = SystemClock.elapsedRealtime()
            publish()
            return when (phase) {
                Phase.LOBBY -> obj(
                    "lobby",
                    "quiz" to quiz.title,
                    "players" to players.size,
                    "nick" to p.nick
                )

                Phase.QUESTION -> questionMsg(p)
                Phase.REVEAL, Phase.LEADERBOARD -> closedMsg(p, rankedPlayers())
                Phase.FINISHED -> finalMsg(p, rankedPlayers())
            }
        }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (buf.size() == 0) null else buf.toString("UTF-8")
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
        }
        return buf.toString("UTF-8")
    }

    private fun writeHttp(s: Socket, code: Int, contentType: String, body: String) {
        writeHttpBytes(s, code, contentType, body.toByteArray(StandardCharsets.UTF_8))
    }

    private fun writeHttpBytes(s: Socket, code: Int, contentType: String, bytes: ByteArray) {
        val statusText = if (code == 204) "No Content" else "OK"
        val header = "HTTP/1.1 $code $statusText\r\n" +
                "Content-Type: $contentType\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                "Cache-Control: no-store\r\n" +
                "Connection: close\r\n\r\n"
        val out = s.getOutputStream()
        out.write(header.toByteArray(StandardCharsets.US_ASCII))
        if (bytes.isNotEmpty()) out.write(bytes)
        out.flush()
    }

    private fun handleTcp(s: Socket, rawIn: BufferedInputStream) {
        val conn = Conn(s)
        var player: P? = null
        try {
            val reader = rawIn.bufferedReader()
            while (true) {
                val line = reader.readLine() ?: break
                val m = JSONObject(line)
                when (m.optString("t")) {
                    "join" -> if (player == null) {
                        player = onJoin(conn, m)
                        if (player == null) break
                    }

                    "answer" -> player?.let {
                        onAnswer(
                            it,
                            m.optInt("q", -1),
                            m.optInt("choice", -1)
                        )
                    }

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
                if (existing.isOnline(SystemClock.elapsedRealtime()) && existing.token != token) {
                    conn.send(obj("error", "code" to "taken"))
                    return null
                }
                existing.conn?.close()
                existing.conn = conn
                existing.isWeb = false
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
            if (removeIfLobby && phase == Phase.LOBBY && !p.isOnline(SystemClock.elapsedRealtime())) {
                players.remove(p.nick.lowercase())
                broadcast(obj("lobby", "players" to players.size))
            }
            publish()
            if (phase == Phase.QUESTION) checkAllAnswered()
        }
    }

    // ------------------------------------------------------------------ game flow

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
        val now = SystemClock.elapsedRealtime()
        val active = players.values.filter { it.isOnline(now) }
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
        players.values.sortedWith(compareByDescending<P> { it.score }.thenBy { it.timeMs }
            .thenBy { it.nick.lowercase() })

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
        ranking.take(3)
            .forEach { top.put(JSONObject().put("nick", it.nick).put("score", it.score)) }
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
        val now = SystemClock.elapsedRealtime()
        val rows = players.values.map {
            PlayerRow(
                nick = it.nick,
                connected = it.isOnline(now),
                rejoined = it.rejoined,
                score = it.score,
                correct = it.correct,
                timeMs = it.timeMs,
                answeredCurrent = it.choice >= 0
            )
        }
        val left = if (phase == Phase.QUESTION && q in quiz.questions.indices) {
            (quiz.questions[q].timeSec * 1000L - (SystemClock.elapsedRealtime() - qStart)).coerceAtLeast(
                0L
            )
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
        if (v.isNotEmpty() && v[0] in "=+-@") v = "'$v"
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

        private val WEB_HTML = """
<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
<title>Sagot</title>
<style>
  :root {
    --bg: #F4F7FC;
    --ink: #102042;
    --muted: #5C6F91;
    --navy: #162C5B;
    --navy-deep: #0F2147;
    --blue: #2563EB;
    --light-blue: #E6EEF9;
    --yellow: #FFB400;
    --cream: #FFF1CC;
    --mint: #DCFCE7;
    --green: #16A34A;
    --green-dark: #166534;
    --red: #DC2626;
    --red-bg: #FEE2E2;
    --border: #DCE5F2;
  }
  * { box-sizing: border-box; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; -webkit-tap-highlight-color: transparent; }
  body { margin: 0; background: var(--bg); color: var(--ink); min-height: 100dvh; display: flex; justify-content: center; }
  body.dark { background: var(--navy-deep); color: #FFFFFF; }
  .wrap { width: 100%; max-width: 480px; min-height: 100dvh; padding: 14px 18px 24px; display: flex; flex-direction: column; }
  .card { background: #FFFFFF; border-radius: 22px; padding: 16px 18px; border: 1px solid var(--border); box-shadow: 0 4px 16px rgba(16,32,66,0.04); }
  .chip { display: inline-flex; align-items: center; gap: 6px; padding: 6px 12px; border-radius: 999px; font-size: 13px; font-weight: 700; background: var(--mint); color: var(--green-dark); }
  .chip .dot { width: 8px; height: 8px; border-radius: 50%; background: var(--green); }
  .chip.dark-chip { background: rgba(255,255,255,0.14); color: #FFFFFF; }
  .logo-img { width: 126px; height: auto; display: inline-block; mix-blend-mode: multiply; margin: -10px 0 -8px; }
  h1 { margin: 0; font-size: 30px; font-weight: 800; letter-spacing: -0.5px; line-height: 1.15; }
  h2 { margin: 0; font-size: 21px; font-weight: 800; line-height: 1.25; }
  .sub { color: var(--muted); font-size: 14px; line-height: 1.4; }
  .dark .sub { color: #BFD3F5; }
  .detail-row { display: flex; justify-content: space-between; align-items: center; font-size: 14px; padding: 5px 0; }
  .detail-row span:first-child { color: var(--muted); }
  .detail-row span:last-child { font-weight: 700; color: var(--ink); }
  .input-wrap { margin-top: 14px; }
  .label { font-size: 13px; font-weight: 700; color: var(--muted); margin-bottom: 6px; display: block; }
  input { width: 100%; padding: 14px 16px; border-radius: 16px; border: 1.5px solid #C8D6EC; background: #FFFFFF; font-size: 17px; font-weight: 600; color: var(--ink); outline: none; }
  input:focus { border-color: var(--blue); }
  .btn { width: 100%; height: 52px; border: none; border-radius: 18px; background: var(--navy); color: #FFFFFF; font-size: 17px; font-weight: 700; cursor: pointer; display: flex; align-items: center; justify-content: center; margin-top: 18px; }
  .btn:disabled { opacity: 0.55; cursor: default; }
  .err { color: var(--red); font-size: 14px; font-weight: 600; margin-top: 8px; }

  /* Live Question (DarkScreen style) */
  .top-bar { display: flex; justify-content: space-between; align-items: center; margin-bottom: 14px; }
  .timer-row { display: flex; align-items: center; gap: 14px; margin-bottom: 18px; }
  .timer-circle { width: 68px; height: 68px; border-radius: 50%; background: var(--yellow); color: var(--navy-deep); font-size: 30px; font-weight: 900; display: flex; align-items: center; justify-content: center; flex-shrink: 0; }
  .prog-track { width: 100%; height: 10px; border-radius: 999px; background: rgba(255,255,255,0.18); overflow: hidden; margin-top: 6px; }
  .prog-fill { height: 100%; background: var(--yellow); border-radius: 999px; transition: width 0.25s linear; }
  .q-text { font-size: 24px; font-weight: 800; line-height: 1.3; margin-bottom: 18px; color: #FFFFFF; }
  .choices { display: flex; flex-direction: column; gap: 10px; }
  .choice { width: 100%; padding: 14px; border-radius: 16px; border: 2px solid transparent; background: #F2F6FD; color: var(--navy); font-size: 16px; font-weight: 700; text-align: left; display: flex; align-items: center; gap: 12px; cursor: pointer; transition: transform 0.08s; }
  .choice:active:not(:disabled) { transform: scale(0.985); }
  .choice.picked { background: #2B2A7A; color: #FFFFFF; border-color: var(--yellow); }
  .choice.dim { opacity: 0.45; }
  .choice.correct { background: var(--green); color: #FFFFFF; }
  .choice.wrong { background: #991B1B; color: #FFFFFF; opacity: 0.85; }
  .badge { width: 34px; height: 34px; border-radius: 10px; color: #FFFFFF; font-weight: 800; font-size: 15px; display: inline-flex; align-items: center; justify-content: center; flex-shrink: 0; }
  .b0 { background: #E11D48; }
  .b1 { background: #2563EB; }
  .b2 { background: #D97706; }
  .b3 { background: #16A34A; }

  /* Reveal & Podium */
  .stat-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 10px; margin-top: 14px; }
  .stat-box { background: var(--light-blue); border-radius: 16px; padding: 12px; text-align: center; }
  .stat-val { font-size: 22px; font-weight: 800; color: var(--navy); }
  .stat-lbl { font-size: 12px; color: var(--muted); font-weight: 600; }
  .podium-row { display: flex; align-items: center; gap: 12px; padding: 10px 0; border-bottom: 1px solid var(--border); }
  .podium-row:last-child { border-bottom: none; }
</style>
</head>
<body>
<div class="wrap" id="app">
  <div style="text-align:center">
    <div><img class="logo-img" src="/logo.png" alt="Sagot"></div>
    <h1>Almost in.</h1>
    <div class="sub" style="margin-top:4px">You are joining a session on the host's network.</div>
  </div>

  <div class="card" style="margin-top:14px">
    <div style="display:flex;align-items:center;gap:12px;margin-bottom:8px">
      <div style="width:42px;height:42px;border-radius:50%;background:var(--light-blue);display:flex;align-items:center;justify-content:center;font-size:20px">&#127891;</div>
      <div>
        <div style="font-size:11px;font-weight:800;color:var(--muted);letter-spacing:0.5px">QUIZ</div>
        <div id="quizTitle" style="font-size:17px;font-weight:800;color:var(--ink)">Sagot Live Quiz</div>
      </div>
    </div>
    <div class="detail-row"><span>Host</span><span id="hostAddr">-</span></div>
    <div class="detail-row"><span>Session</span><span id="sessCode">-</span></div>
  </div>

  <div class="input-wrap">
    <label class="label" for="nickInp">Your nickname</label>
    <input id="nickInp" maxlength="16" placeholder="e.g. Ayesha" autocomplete="off">
    <div id="errBox" class="err"></div>
    <div id="hintBox" class="sub" style="font-size:13px;margin-top:6px">Your nickname saves your spot and score if your signal drops.</div>
  </div>

  <button id="joinBtn" class="btn" type="button" onclick="join()">Join quiz</button>
</div>

<script>
var params = new URLSearchParams(location.search);
var session = params.get('s') || '';
var nick = localStorage.getItem('sagot_nick_' + session) || '';
var token = localStorage.getItem('sagot_tok_' + session) || '';
var lastKey = '';

document.getElementById('hostAddr').textContent = location.host;
document.getElementById('sessCode').textContent = session || 'Live';
var inp = document.getElementById('nickInp');
if (inp && nick) inp.value = nick;

function showErr(msg) {
  var box = document.getElementById('errBox');
  var hint = document.getElementById('hintBox');
  if (box) box.textContent = msg || '';
  if (hint) hint.style.display = msg ? 'none' : 'block';
}

function join() {
  var inp = document.getElementById('nickInp');
  var btn = document.getElementById('joinBtn');
  var val = (inp ? inp.value : nick).trim();
  if (!val) { showErr('Please enter a nickname.'); return; }
  showErr('');
  if (btn) { btn.disabled = true; btn.textContent = 'Connecting\u2026'; }

  var url = '/api/join?s=' + encodeURIComponent(session) +
            '&nick=' + encodeURIComponent(val) +
            '&token=' + encodeURIComponent(token);

  fetch(url)
    .then(function(r) { return r.json(); })
    .then(function(res) {
      if (btn) { btn.disabled = false; btn.textContent = 'Join quiz'; }
      if (res.t === 'error') {
        var map = {
          session: "That session isn't running on this host anymore. Scan the latest code.",
          nick: 'Please enter a nickname.',
          taken: 'That nickname is already in use. Pick another one.',
          started: "This quiz already started. New players can't join now.",
          full: 'This quiz is full (20 players).'
        };
        showErr(map[res.code] || "Couldn't reach the host. Check your Wi-Fi or hotspot.");
      } else {
        nick = res.nick;
        token = res.token;
        localStorage.setItem('sagot_nick_' + session, nick);
        localStorage.setItem('sagot_tok_' + session, token);
        poll();
      }
    })
    .catch(function() {
      if (btn) { btn.disabled = false; btn.textContent = 'Join quiz'; }
      showErr("Couldn't reach the host. Check you're on the host's Wi-Fi or hotspot.");
    });
}

function answer(q, choice) {
  var url = '/api/answer?nick=' + encodeURIComponent(nick) +
            '&token=' + encodeURIComponent(token) +
            '&q=' + q + '&choice=' + choice;
  fetch(url).then(function(r) { return r.json(); }).then(renderState).catch(function() {});
}

function setDark(on) {
  document.body.className = on ? 'dark' : '';
}

function renderState(s) {
  var app = document.getElementById('app');
  if (s.t === 'lobby_info') {
    setDark(false);
    var titleEl = document.getElementById('quizTitle');
    if (titleEl && s.quiz) titleEl.textContent = s.quiz;
    return;
  }
  if (s.t === 'ended') {
    setDark(false);
    app.innerHTML =
      '<div class="card" style="margin:auto;text-align:center;padding:28px 20px">' +
        '<div style="font-size:44px;margin-bottom:8px">&#128075;</div>' +
        '<h2>Session ended</h2>' +
        '<div class="sub" style="margin-top:6px">The host closed this quiz session.</div>' +
      '</div>';
    return;
  }
  if (s.t === 'lobby') {
    setDark(false);
    app.innerHTML =
      '<div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:16px">' +
        '<span style="font-weight:800;font-size:18px;color:var(--navy)">Sagot</span>' +
        '<span class="chip"><span class="dot"></span>Connected</span>' +
      '</div>' +
      '<div class="card" style="text-align:center;padding:28px 20px">' +
        '<div style="width:68px;height:68px;border-radius:50%;background:var(--cream);margin:0 auto 12px;display:flex;align-items:center;justify-content:center;font-size:32px">&#127881;</div>' +
        '<div class="sub" style="font-weight:700;color:var(--green-dark)">YOU\'RE IN!</div>' +
        '<h1 style="margin-top:4px">' + s.nick + '</h1>' +
        '<div class="sub" style="margin-top:8px">See your name on the host\'s screen? Get ready!</div>' +
      '</div>' +
      '<div class="card" style="margin-top:12px;display:flex;justify-content:space-between;align-items:center">' +
        '<div><div style="font-weight:700">' + (s.quiz || 'Live Quiz') + '</div><div class="sub">Waiting for host to start\u2026</div></div>' +
        '<div style="background:var(--light-blue);color:var(--navy);font-weight:800;padding:8px 14px;border-radius:14px">' + s.players + ' in</div>' +
      '</div>';
    return;
  }
  if (s.t === 'question') {
    setDark(true);
    var letters = ['A', 'B', 'C', 'D'];
    var sec = Math.ceil((s.remainingMs || 0) / 1000);
    var pct = Math.max(0, Math.min(100, ((s.remainingMs || 0) / ((s.limitSec || 20) * 1000)) * 100));
    var btns = '';
    for (var i = 0; i < s.choices.length; i++) {
      var cls = 'choice';
      if (s.choice >= 0) cls += (s.choice === i) ? ' picked' : ' dim';
      var dis = (s.choice >= 0) ? ' disabled' : '';
      btns += '<button class="' + cls + '"' + dis + ' onclick="answer(' + s.index + ',' + i + ')">' +
              '<span class="badge b' + i + '">' + letters[i] + '</span><span>' + s.choices[i] + '</span></button>';
    }
    var statusHtml = (s.choice >= 0)
      ? '<div style="margin-top:16px;text-align:center;background:rgba(255,255,255,0.1);padding:12px;border-radius:14px;font-weight:700;color:#FFE59E">&#10003; Answer locked in! Waiting for others\u2026</div>'
      : '';
    app.innerHTML =
      '<div class="top-bar">' +
        '<span style="color:#BFD3F5;font-weight:700">Question ' + (s.index + 1) + ' of ' + s.total + '</span>' +
        '<span class="chip dark-chip">' + s.limitSec + ' sec</span>' +
      '</div>' +
      '<div class="timer-row">' +
        '<div class="timer-circle">' + sec + '</div>' +
        '<div style="flex:1"><div class="sub" style="font-size:13px">Seconds left</div><div class="prog-track"><div class="prog-fill" style="width:' + pct + '%"></div></div></div>' +
      '</div>' +
      '<div class="q-text">' + s.text + '</div>' +
      '<div class="choices">' + btns + '</div>' +
      statusHtml;
    return;
  }
  if (s.t === 'closed') {
    setDark(false);
    var icon = s.timedOut ? '&#9200;' : (s.correct ? '&#9989;' : '&#10060;');
    var title = s.timedOut ? "Time's up!" : (s.correct ? 'Correct!' : 'Not quite');
    var bg = s.correct ? 'var(--mint)' : 'var(--red-bg)';
    var fg = s.correct ? 'var(--green-dark)' : 'var(--red)';
    app.innerHTML =
      '<div style="margin-bottom:14px"><span style="font-weight:800;font-size:18px;color:var(--navy)">Question ' + (s.index + 1) + ' of ' + s.total + '</span></div>' +
      '<div class="card" style="text-align:center;background:' + bg + ';border-color:transparent;padding:26px 18px">' +
        '<div style="font-size:48px">' + icon + '</div>' +
        '<h1 style="color:' + fg + ';margin-top:6px">' + title + '</h1>' +
        '<div style="font-weight:800;font-size:18px;color:' + fg + ';margin-top:4px">+' + s.points + ' pts</div>' +
      '</div>' +
      '<div class="card" style="margin-top:12px">' +
        '<div class="stat-grid" style="margin-top:0">' +
          '<div class="stat-box"><div class="stat-val">' + s.score + '</div><div class="stat-lbl">Total score</div></div>' +
          '<div class="stat-box"><div class="stat-val">#' + s.place + ' <span style="font-size:14px;color:var(--muted)">/ ' + s.players + '</span></div><div class="stat-lbl">Current rank</div></div>' +
        '</div>' +
      '</div>' +
      '<div class="sub" style="text-align:center;margin-top:16px">Look at the host\'s screen for the leaderboard\u2026</div>';
    return;
  }
  if (s.t === 'final') {
    setDark(false);
    var medals = ['&#129351;', '&#129352;', '&#129353;'];
    var topHtml = '';
    if (s.top && s.top.length) {
      topHtml = '<div class="card" style="margin-top:12px"><div style="font-size:12px;font-weight:800;color:var(--muted);margin-bottom:6px">TOP PLAYERS</div>';
      for (var j = 0; j < s.top.length; j++) {
        topHtml += '<div class="podium-row">' +
          '<span style="font-size:22px;width:32px">' + (medals[j] || (j + 1) + '.') + '</span>' +
          '<span style="font-weight:700;flex:1">' + s.top[j].nick + '</span>' +
          '<span style="font-weight:800">' + s.top[j].score + '</span>' +
        '</div>';
      }
      topHtml += '</div>';
    }
    app.innerHTML =
      '<div style="text-align:center;margin-top:10px">' +
        '<div style="font-size:64px">&#127942;</div>' +
        '<h1>Quiz complete!</h1>' +
        '<div class="sub" style="margin-top:4px">You finished <b>#' + s.place + ' of ' + s.players + '</b></div>' +
      '</div>' +
      '<div class="card" style="margin-top:16px">' +
        '<div class="stat-grid" style="margin-top:0">' +
          '<div class="stat-box"><div class="stat-val">' + s.score + '</div><div class="stat-lbl">Final points</div></div>' +
          '<div class="stat-box"><div class="stat-val">' + s.correct + ' / ' + s.totalQuestions + '</div><div class="stat-lbl">Correct answers</div></div>' +
        '</div>' +
      '</div>' +
      topHtml;
  }
}

function poll() {
  fetch('/api/state?nick=' + encodeURIComponent(nick) + '&token=' + encodeURIComponent(token))
    .then(function(r) { return r.json(); })
    .then(renderState)
    .catch(function() {});
}
poll();
setInterval(poll, 700);
</script>
</body>
</html>
        """.trimIndent()
    }
}
