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
import java.io.File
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

    private val trophyPngBytes: ByteArray by lazy {
        try {
            val bmp = BitmapFactory.decodeResource(context.resources, R.drawable.sagot_trophy)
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
        "http://$address:$port/?s=$sessionId&q=${Uri.encode(quiz.title)}"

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

            if (path.startsWith("/trophy.png")) {
                writeHttpBytes(s, 200, "image/png", trophyPngBytes)
                return
            }

            if (path.startsWith("/sagot.apk")) {
                val apkFile = File(context.applicationInfo.sourceDir)
                if (apkFile.exists()) {
                    writeHttpFile(s, "application/vnd.android.package-archive", "sagot.apk", apkFile)
                } else {
                    writeHttp(s, 404, "text/plain", "APK not found")
                }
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
                    val html = WEB_HTML.replace("__QUIZ_TITLE__", escapeHtml(quiz.title))
                    writeHttp(s, 200, "text/html; charset=utf-8", html)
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
                if (phase != Phase.LOBBY) {
                    existing.rejoined = true
                }
                p = existing
                rejoin = phase != Phase.LOBBY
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
        val statusText = if (code == 204) "No Content" else if (code == 404) "Not Found" else "OK"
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

    private fun writeHttpFile(s: Socket, contentType: String, filename: String, file: File) {
        val header = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: $contentType\r\n" +
                "Content-Disposition: attachment; filename=\"$filename\"\r\n" +
                "Content-Length: ${file.length()}\r\n" +
                "Cache-Control: no-store\r\n" +
                "Connection: close\r\n\r\n"
        val out = s.getOutputStream()
        out.write(header.toByteArray(StandardCharsets.US_ASCII))
        file.inputStream().use { input ->
            input.copyTo(out, bufferSize = 16_384)
        }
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
                if (phase != Phase.LOBBY) {
                    existing.rejoined = true
                }
                p = existing
                rejoin = phase != Phase.LOBBY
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
            if (qIndex == -1) {
                players.values.forEach { it.rejoined = false }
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
        "choices" to JSONArray(quiz.questions[qIndex].choices),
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
            "quiz" to quiz.title,
            "nick" to p.nick,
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

    private fun escapeHtml(s: String): String =
        s.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;")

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
    --navy-deep: #20376A;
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
  .logo-img { width: 126px; height: auto; display: block; mix-blend-mode: multiply; margin: 0 auto 6px; }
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
</style>
</head>
<body>
<div class="wrap" id="app">
  <div style="padding-top:4px;text-align:center">
    <div style="text-align:left;font-size:22px;font-weight:700;color:#1A1E36;margin-bottom:4px">&#8592;</div>
    <img class="logo-img" src="/logo.png" alt="Sagot">
    <h1 style="font-size:32px;font-weight:800;color:#1A1E36">Almost in.</h1>
    <div class="sub" style="margin-top:6px;font-size:15px">You are joining a session on the host's network.</div>
  </div>

  <div class="card" style="margin-top:20px;border-radius:20px;padding:16px 18px">
    <div style="display:flex;align-items:center;gap:14px;margin-bottom:12px">
      <div style="width:44px;height:44px;border-radius:50%;background:#E6EEF9;display:flex;align-items:center;justify-content:center;font-size:20px">&#127891;</div>
      <div>
        <div style="font-size:11px;font-weight:800;color:#5C6F91;letter-spacing:0.6px">QUIZ</div>
        <div id="quizTitle" style="font-size:17px;font-weight:800;color:#1A1E36;margin-top:2px">__QUIZ_TITLE__</div>
      </div>
    </div>
    <div class="detail-row"><span>Host address</span><span id="hostAddr">-</span></div>
    <div class="detail-row"><span>Session</span><span id="sessCode">-</span></div>
  </div>

  <div class="input-wrap" style="margin-top:18px">
    <label class="label" for="nickInp" style="color:#1A1E36;font-size:14px">Your nickname</label>
    <div style="position:relative;display:flex;align-items:center">
      <span style="position:absolute;left:16px;font-size:16px;color:#334155">&#128100;</span>
      <input id="nickInp" maxlength="16" placeholder="e.g. Ayesha" autocomplete="off" style="padding-left:42px;border-radius:14px;border:1.5px solid #94A3B8">
    </div>
    <div id="errBox" class="err"></div>
    <div id="hintBox" class="sub" style="font-size:13px;margin-top:8px">Your nickname saves your spot and score if your signal drops.</div>
  </div>

  <button id="joinBtn" class="btn" type="button" onclick="join()" style="margin-top:auto;background:#3366A8;border-radius:14px;height:52px">Join quiz</button>
</div>

<script>
var params = new URLSearchParams(location.search);
var session = params.get('s') || localStorage.getItem('sagot_last_session') || '';
var nick = session ? (localStorage.getItem('sagot_nick_' + session) || '') : '';
var token = session ? (localStorage.getItem('sagot_tok_' + session) || '') : '';
var lastKey = '';
var currentQuizTitle = document.getElementById('quizTitle').textContent || 'Sagot Live Quiz';

document.getElementById('hostAddr').textContent = location.host.replace(':', ' : ');
document.getElementById('sessCode').textContent = session || 'Live';
var inp = document.getElementById('nickInp');
if (inp && nick) inp.value = nick;

function setDark(on) {
  document.body.classList.toggle('dark', !!on);
}

function showError(code) {
  var map = {
    session: 'Invalid session code. Re-scan the QR code on the host screen.',
    nick: 'Enter a nickname to join.',
    taken: 'That nickname is already active in this game.',
    started: 'This quiz has already started.',
    full: 'This quiz room is full.'
  };
  var el = document.getElementById('errBox');
  if (el) el.textContent = map[code] || 'Could not join. Please try again.';
}

function showJoiningScreen(playerName) {
  var app = document.getElementById('app');
  if (!app) return;
  setDark(false);
  var formattedHost = location.host.replace(':', ' : ');
  app.innerHTML =
    '<div style="padding-top:4px;text-align:center">' +
      '<div style="text-align:left;font-size:20px;font-weight:700;color:#1A1E36;margin-bottom:4px">&#8249;</div>' +
      '<img class="logo-img" src="/logo.png" alt="Sagot">' +
      '<h1 style="font-size:30px;font-weight:800;color:#1A1E36">Joining the quiz...</h1>' +
      '<div class="sub" style="margin-top:6px;font-size:14px">Connecting to the host. Keep this screen open while we save your place.</div>' +
    '</div>' +

    '<div class="card" style="margin-top:18px;border-radius:18px;padding:14px 16px;display:flex;align-items:center;gap:14px">' +
      '<div style="width:42px;height:42px;border-radius:50%;background:#E6EEF9;display:flex;align-items:center;justify-content:center;font-size:19px">&#128246;</div>' +
      '<div>' +
        '<div style="font-size:11px;font-weight:800;color:#1A1E36;letter-spacing:0.6px">QUIZ</div>' +
        '<div style="font-size:16px;font-weight:800;color:#1A1E36;margin-top:2px">' + currentQuizTitle + '</div>' +
      '</div>' +
    '</div>' +

    '<div class="card" style="margin-top:12px;border-radius:18px;padding:14px 16px">' +
      '<div class="detail-row" style="padding-bottom:10px;border-bottom:1px solid #EEF2F6"><span>Host address</span><span>' + formattedHost + '</span></div>' +
      '<div class="detail-row" style="padding-top:10px"><span>Session</span><span>' + (session || 'Live') + '</span></div>' +
    '</div>' +

    '<div style="width:100%;height:7px;border-radius:999px;background:#DCE6F5;overflow:hidden;margin:20px 0 18px">' +
      '<div style="width:38%;height:100%;background:#3366A8;border-radius:999px"></div>' +
    '</div>' +

    '<div>' +
      '<div style="font-size:16px;font-weight:800;color:#1A1E36">Joining as ' + playerName + '</div>' +
      '<div class="sub" style="font-size:13px;margin-top:4px">This usually takes a few seconds. Your phone must stay on the host\u2019s Wi-Fi.</div>' +
    '</div>' +

    '<button disabled class="btn" style="margin-top:auto;background:#DCE8F5;color:#5C6F91;opacity:1;border-radius:14px;height:52px">Connecting...</button>';
}

function join() {
  var input = document.getElementById('nickInp');
  var val = (input ? input.value : nick).trim();
  if (!val) {
    showError('nick');
    return;
  }
  showJoiningScreen(val);

  fetch('/api/join?s=' + encodeURIComponent(session) + '&nick=' + encodeURIComponent(val) + '&token=' + encodeURIComponent(token))
    .then(function(r) { return r.json(); })
    .then(function(d) {
      if (d.t === 'error') {
        localStorage.removeItem('sagot_nick_' + session);
        localStorage.removeItem('sagot_tok_' + session);
        localStorage.removeItem('sagot_last_session');
        location.href = location.pathname;
        return;
      }
      nick = d.nick;
      token = d.token;
      if (d.session) {
        session = d.session;
        localStorage.setItem('sagot_last_session', session);
        if (history && history.replaceState) {
          history.replaceState(null, '', '/?s=' + encodeURIComponent(session));
        }
      }
      if (d.quiz) currentQuizTitle = d.quiz;
      localStorage.setItem('sagot_nick_' + session, nick);
      localStorage.setItem('sagot_tok_' + session, token);
      poll();
    })
    .catch(function() {
      location.reload();
    });
}

function sendAnswer(qIdx, choiceIdx) {
  fetch('/api/answer?nick=' + encodeURIComponent(nick) + '&token=' + encodeURIComponent(token) + '&q=' + qIdx + '&choice=' + choiceIdx)
    .then(function(r) { return r.json(); })
    .then(function(s) { render(s); })
    .catch(function() {});
}

function ordinal(n) {
  var mod100 = n % 100;
  if (mod100 >= 11 && mod100 <= 13) return n + 'th';
  switch (n % 10) {
    case 1: return n + 'st';
    case 2: return n + 'nd';
    case 3: return n + 'rd';
    default: return n + 'th';
  }
}

function openAppModal(title, desc) {
  var m = document.getElementById('appModal');
  var t = document.getElementById('modalTitle');
  var d = document.getElementById('modalDesc');
  if (t && title) t.textContent = title;
  if (d && desc) d.textContent = desc;
  if (m) m.style.display = 'flex';
}

function closeAppModal() {
  var m = document.getElementById('appModal');
  if (m) m.style.display = 'none';
}

function backToHome() {
  localStorage.removeItem('sagot_nick_' + session);
  localStorage.removeItem('sagot_tok_' + session);
  localStorage.removeItem('sagot_last_session');
  location.href = location.pathname;
}

function render(s) {
  var app = document.getElementById('app');
  if (!app || !s) return;

  if (s.t === 'lobby_info') {
    if (s.quiz) {
      currentQuizTitle = s.quiz;
      var qt = document.getElementById('quizTitle');
      if (qt) qt.textContent = s.quiz;
    }
    if (s.session && !session) {
      session = s.session;
      var sc = document.getElementById('sessCode');
      if (sc) sc.textContent = session;
    }
    return;
  }

  if (s.t === 'ended') {
    setDark(false);
    app.innerHTML =
      '<div style="margin:auto;text-align:center;padding:24px 0">' +
        '<h1>Session ended</h1>' +
        '<div class="sub" style="margin-top:8px">The host closed this quiz session.</div>' +
      '</div>';
    return;
  }

  if (s.t === 'lobby') {
    setDark(false);
    if (s.quiz) currentQuizTitle = s.quiz;
    app.innerHTML =
      '<div class="top-bar">' +
        '<span class="chip"><span class="dot"></span>Connected</span>' +
        '<span style="font-size:13px;font-weight:700;color:var(--muted)">' + (s.players || 1) + ' player' + ((s.players || 1) === 1 ? '' : 's') + '</span>' +
      '</div>' +
      '<div style="text-align:center;margin:28px 0 20px">' +
        '<div><img class="logo-img" src="/logo.png" alt="Sagot"></div>' +
        '<h1>You\u2019re in, ' + (s.nick || nick) + '!</h1>' +
        '<div class="sub" style="margin-top:8px">Waiting for the host to start <b>' + (s.quiz || 'the quiz') + '</b>\u2026</div>' +
      '</div>' +
      '<div class="card" style="text-align:center;margin-top:auto">' +
        '<div style="font-size:14px;font-weight:700;color:var(--navy)">Keep this screen open</div>' +
        '<div class="sub" style="font-size:13px;margin-top:4px">Questions will appear here automatically.</div>' +
      '</div>';
    return;
  }

  if (s.t === 'question') {
    setDark(true);
    var sec = Math.max(0, Math.ceil((s.remainingMs || 0) / 1000));
    var pct = s.limitSec > 0 ? Math.max(0, Math.min(100, ((s.remainingMs || 0) / (s.limitSec * 1000)) * 100)) : 0;
    var letters = ['A', 'B', 'C', 'D'];
    var choices = s.choices || [];
    var picked = typeof s.choice === 'number' && s.choice >= 0;

    var key = 'q_' + s.index + '_' + s.choice;
    if (key === lastKey) {
      var tc = document.getElementById('timerCircle');
      var pf = document.getElementById('progFill');
      if (tc) tc.textContent = sec;
      if (pf) pf.style.width = pct + '%';
      return;
    }
    lastKey = key;

    var btns = '';
    for (var i = 0; i < choices.length; i++) {
      var cls = 'choice';
      if (picked) cls += (i === s.choice ? ' picked' : ' dim');
      btns +=
        '<button class="' + cls + '" ' + (picked ? 'disabled' : 'onclick="sendAnswer(' + s.index + ',' + i + ')"') + '>' +
          '<span class="badge b' + i + '">' + (letters[i] || '') + '</span>' +
          '<span>' + choices[i] + '</span>' +
        '</button>';
    }

    app.innerHTML =
      '<div class="top-bar">' +
        '<span style="color:#E2ECFF;font-weight:700;font-size:14px">Question ' + (s.index + 1) + ' of ' + s.total + '</span>' +
        '<span class="chip dark-chip" style="font-size:12px;padding:6px 14px">' + (picked ? 'Answer locked' : 'Live') + '</span>' +
      '</div>' +
      '<div class="timer-row">' +
        '<div id="timerCircle" class="timer-circle">' + sec + '</div>' +
        '<div style="flex:1">' +
          '<div style="font-size:12px;font-weight:700;color:#BFD3F5;letter-spacing:0.5px">' + (picked ? 'WAITING FOR OTHERS\u2026' : 'TIME REMAINING') + '</div>' +
          '<div class="prog-track"><div id="progFill" class="prog-fill" style="width:' + pct + '%"></div></div>' +
        '</div>' +
      '</div>' +
      '<div class="q-text">' + (s.text || '') + '</div>' +
      '<div class="choices">' + btns + '</div>';
    return;
  }

  if (s.t === 'closed') {
    lastKey = '';
    setDark(true);
    var letters = ['A', 'B', 'C', 'D'];
    var choices = s.choices || [];
    var pillText = s.timedOut ? 'No answer' : 'Answer received';
    var title = s.timedOut ? 'Time\u2019s up' : (s.correct ? 'Correct!' : 'Not quite');
    var choseText = s.timedOut
      ? 'No answer was submitted before the timer ended.'
      : 'You chose ' + (letters[s.choice] || '') + ' \u00B7 ' + (choices[s.choice] || '');
    var correctLetter = letters[s.correctIndex] || '';
    var correctText = choices[s.correctIndex] || '';
    var ptsLine = s.correct
      ? '+' + (s.points || 0).toLocaleString() + ' points this question'
      : '+0 points this question';
    var scoreNote = s.correct
      ? 'Your points were added to your total.'
      : 'Your score is unchanged.';

    app.innerHTML =
      '<div class="top-bar">' +
        '<span style="color:#E2ECFF;font-weight:700;font-size:14px">Question ' + (s.index + 1) + ' of ' + s.total + '</span>' +
        '<span class="chip dark-chip" style="font-size:12px;padding:6px 14px">' + pillText + '</span>' +
      '</div>' +

      '<div style="text-align:center;margin:46px 0 28px;padding:0 12px">' +
        '<h1 style="font-size:34px;font-weight:800;color:#FFFFFF;letter-spacing:-0.4px">' + title + '</h1>' +
        '<div style="color:#C8D8F5;font-size:15px;font-weight:500;line-height:1.4;margin-top:8px">' + choseText + '</div>' +
      '</div>' +

      '<div class="card" style="background:#FFFFFF;border-radius:20px;padding:18px 20px;border:none;box-shadow:0 8px 24px rgba(0,0,0,0.16)">' +
        '<div style="font-size:11px;font-weight:800;color:#64748B;letter-spacing:0.8px">CORRECT ANSWER</div>' +
        '<div style="font-size:20px;font-weight:800;color:#1B3264;margin-top:6px">' + correctLetter + ' \u00B7 ' + correctText + '</div>' +
        '<div style="font-size:13px;font-weight:600;color:#64748B;margin-top:8px">' + ptsLine + '</div>' +
      '</div>' +

      '<div style="text-align:center;color:#C8D8F5;font-size:13px;margin:18px 0 14px">' + scoreNote + '</div>' +

      '<div style="display:flex;flex-direction:column;gap:10px">' +
        '<div style="background:rgba(255,255,255,0.12);border-radius:999px;padding:13px 20px;display:flex;align-items:center;justify-content:space-between">' +
          '<div style="display:flex;align-items:center;gap:10px;font-weight:700;font-size:15px;color:#FFFFFF">' +
            '<span style="font-size:18px">&#127942;</span><span>Your place</span>' +
          '</div>' +
          '<span style="font-weight:800;font-size:16px;color:#FFFFFF">' + ordinal(s.place) + ' of ' + s.players + '</span>' +
        '</div>' +
        '<div style="background:rgba(255,255,255,0.12);border-radius:999px;padding:13px 20px;display:flex;align-items:center;justify-content:space-between">' +
          '<div style="display:flex;align-items:center;gap:10px;font-weight:700;font-size:15px;color:#FFFFFF">' +
            '<span style="font-size:18px">&#11088;</span><span>Total score</span>' +
          '</div>' +
          '<span style="font-weight:800;font-size:16px;color:#FFFFFF">' + (s.score || 0).toLocaleString() + '</span>' +
        '</div>' +
      '</div>' +

      '<div style="text-align:center;color:#E2ECFF;font-size:14px;font-weight:600;margin-top:20px">&#10035; Waiting for the next question\u2026</div>' +
      '<div style="text-align:center;color:#A5BCE4;font-size:12px;line-height:1.4;margin-top:auto;padding-top:16px">The next question starts when the host is ready.</div>';
    return;
  }

  if (s.t === 'final') {
    var modalEl = document.getElementById('appModal');
    if (lastKey === 'final' && modalEl) {
      return;
    }
    lastKey = 'final';
    setDark(false);
    var playerNick = s.nick || nick || 'Player';
    var quizName = s.quiz || currentQuizTitle || 'Sagot Live Quiz';
    var placeStr = ordinal(s.place || 1);
    var totalPlayers = s.players || 1;
    var finalPts = (s.score || 0).toLocaleString();

    app.innerHTML =
      '<div style="display:flex;justify-content:space-between;align-items:flex-start;margin-bottom:14px">' +
        '<div style="padding-top:6px">' +
          '<div style="font-size:13px;font-weight:600;color:#64748B">' + quizName + '</div>' +
          '<h1 style="font-size:28px;font-weight:800;color:#1A1E36;margin-top:4px">Quiz complete</h1>' +
        '</div>' +
        '<svg width="62" height="62" viewBox="0 0 64 64" fill="none">' +
          '<line x1="12" y1="37" x2="21" y2="9" stroke="#FBBF24" stroke-width="5.5" stroke-linecap="round"/>' +
          '<line x1="18" y1="42" x2="40" y2="15" stroke="#FBBF24" stroke-width="5.5" stroke-linecap="round"/>' +
          '<line x1="22" y1="50" x2="54" y2="33" stroke="#FBBF24" stroke-width="5.5" stroke-linecap="round"/>' +
          '<line x1="22" y1="58" x2="59" y2="56" stroke="#FBBF24" stroke-width="5.5" stroke-linecap="round"/>' +
        '</svg>' +
      '</div>' +

      '<div style="background:#20376A;border-radius:24px;padding:22px 20px;text-align:center;color:#FFFFFF;box-shadow:0 8px 24px rgba(32,55,106,0.22)">' +
        '<img src="/trophy.png" alt="Trophy" style="width:112px;height:112px;object-fit:contain;display:block;margin:0 auto 8px">' +
        '<div style="font-size:15px;font-weight:600">' + playerNick + ', you finished</div>' +
        '<div style="font-size:52px;font-weight:900;color:#FFB800;line-height:1.05;margin:2px 0">' + placeStr + '</div>' +
        '<div style="font-size:14px;color:#D6E2F8">of ' + totalPlayers + ' players</div>' +
        '<div style="height:1px;background:rgba(255,255,255,0.22);margin:16px 0 14px"></div>' +
        '<div style="font-size:22px;font-weight:800">' + finalPts + ' points</div>' +
      '</div>' +

      '<div style="display:flex;flex-direction:column;gap:12px;margin-top:18px">' +
        '<button type="button" onclick="openAppModal(\'Download the Sagot app\', \'Hosting your own quizzes, creating questions, and exporting CSV results require the Sagot Android app.\')" ' +
          'style="width:100%;text-align:left;cursor:pointer;background:#FFFFFF;border:1.2px solid #CBD5E1;border-radius:999px;padding:12px 14px;display:flex;align-items:center;gap:12px">' +
          '<div style="width:40px;height:40px;border-radius:50%;background:#FFB800;display:flex;align-items:center;justify-content:center;font-size:18px;flex-shrink:0">&#128423;</div>' +
          '<div style="flex:1">' +
            '<div style="font-size:15px;font-weight:700;color:#1A1E36">Host your own quiz</div>' +
            '<div style="font-size:12px;color:#64748B">Great for reports and presentations</div>' +
          '</div>' +
          '<span style="color:#20376A;font-size:18px;font-weight:700">&#8250;</span>' +
        '</button>' +

        '<button type="button" onclick="openAppModal(\'Download the Sagot app\', \'Sending your score via SMS and saving your quiz history require the Sagot Android app.\')" ' +
          'style="width:100%;text-align:left;cursor:pointer;background:#FFFFFF;border:1.5px dashed #CBD5E1;border-radius:999px;padding:12px 14px;display:flex;align-items:center;gap:12px">' +
          '<div style="width:40px;height:40px;border-radius:50%;background:#EEF2FF;display:flex;align-items:center;justify-content:center;font-size:18px;flex-shrink:0">&#128172;</div>' +
          '<div style="flex:1">' +
            '<div style="font-size:15px;font-weight:700;color:#1A1E36">Get my score by SMS</div>' +
            '<div style="font-size:12px;color:#64748B">Optional \u00B7 uses carrier SMS, not mobile data</div>' +
          '</div>' +
          '<span style="color:#20376A;font-size:18px;font-weight:700">&#8250;</span>' +
        '</button>' +
      '</div>' +

      '<button type="button" onclick="backToHome()" ' +
        'style="width:100%;height:50px;border:none;border-radius:14px;background:#3366A8;color:#FFFFFF;font-size:16px;font-weight:700;cursor:pointer;margin-top:auto">Back to home</button>' +

      '<div id="appModal" style="display:none;position:fixed;inset:0;background:rgba(16,32,66,0.55);z-index:50;align-items:center;justify-content:center;padding:20px">' +
        '<div style="background:#FFFFFF;border-radius:24px;padding:22px 20px;max-width:360px;width:100%;text-align:center;box-shadow:0 16px 40px rgba(0,0,0,0.22)">' +
          '<img class="logo-img" src="/logo.png" alt="Sagot" style="width:104px;margin:0 auto 8px">' +
          '<h2 id="modalTitle" style="font-size:21px;font-weight:800;color:#1A1E36">Download the Sagot app</h2>' +
          '<div id="modalDesc" class="sub" style="margin-top:8px;font-size:14px;line-height:1.45">Install the Sagot Android app to host quizzes and unlock all features.</div>' +
          '<a href="/sagot.apk" download="sagot.apk" style="display:flex;align-items:center;justify-content:center;width:100%;height:48px;border-radius:14px;background:#3366A8;color:#FFFFFF;font-size:15px;font-weight:700;text-decoration:none;margin-top:18px">Download Sagot App (APK)</a>' +
          '<button type="button" onclick="closeAppModal()" style="width:100%;height:44px;border:none;border-radius:14px;background:#EEF2F6;color:#1A1E36;font-size:14px;font-weight:700;cursor:pointer;margin-top:8px">Close</button>' +
        '</div>' +
      '</div>';
    return;
  }
}

function poll() {
  fetch('/api/state?nick=' + encodeURIComponent(nick) + '&token=' + encodeURIComponent(token))
    .then(function(r) { return r.json(); })
    .then(function(s) { render(s); })
    .catch(function() {});
}

if (nick && token) {
  join();
} else {
  poll();
}
setInterval(poll, 700);
</script>
</body>
</html>
""".trimIndent()
    }
}
