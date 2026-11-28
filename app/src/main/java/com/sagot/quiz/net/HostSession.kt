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
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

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
            try { s.close() } catch (_: Exception) {}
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
            try { s.close() } catch (_: Exception) {}
        }
    }

    private fun handleWebJoin(session: String, rawNick: String, token: String): JSONObject =
        synchronized(lock) {
            if (session.isNotEmpty() && session != sessionId) return obj("error", "code" to "session")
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
                return obj("lobby_info", "quiz" to quiz.title, "session" to sessionId, "players" to players.size)
            }
            p.isWeb = true
            p.lastSeenMs = SystemClock.elapsedRealtime()
            publish()
            return when (phase) {
                Phase.LOBBY -> obj("lobby", "quiz" to quiz.title, "players" to players.size, "nick" to p.nick)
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
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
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
<title>Sagot Quiz</title>
<style>
  *{box-sizing:border-box;font-family:system-ui,-apple-system,sans-serif}
  body{margin:0;background:#F3F7FD;color:#111E38;display:flex;justify-content:center;min-height:100vh}
  .wrap{width:100%;max-width:480px;padding:20px;display:flex;flex-direction:column;gap:14px}
  .card{background:#fff;border-radius:20px;padding:20px;border:1px solid #DCE5F2;box-shadow:0 4px 16px rgba(17,30,56,.05)}
  h1{margin:0;font-size:26px;color:#1A356B}
  .sub{color:#5A6B8C;font-size:14px;margin-top:4px}
  input{width:100%;padding:14px;border-radius:14px;border:1.5px solid #C8D6EC;font-size:17px;margin-top:10px}
  button.primary{width:100%;padding:15px;border:none;border-radius:16px;background:#1A356B;color:#fff;font-size:17px;font-weight:700;margin-top:12px;cursor:pointer}
  button.primary:disabled{opacity:0.6}
  .choice{width:100%;padding:16px;border-radius:16px;border:2px solid #DCE5F2;background:#fff;text-align:left;font-size:16px;font-weight:700;color:#111E38;display:flex;align-items:center;gap:12px;cursor:pointer}
  .choice.picked{background:#1A356B;color:#fff;border-color:#1A356B}
  .badge{width:32px;height:32px;border-radius:10px;background:#E3ECFA;color:#1A356B;display:inline-flex;align-items:center;justify-content:center;font-weight:800;flex-shrink:0}
  .err{color:#DC2626;font-weight:600;font-size:14px;margin-top:8px}
  .pill{display:inline-block;padding:6px 12px;border-radius:99px;background:#DCFCE7;color:#166534;font-weight:700;font-size:13px}
</style>
</head>
<body>
<div class="wrap" id="app">
  <div class="card" id="joinCard">
    <div class="pill">Connected</div>
    <h1 id="quizTitle" style="margin-top:10px">Sagot Live Quiz</h1>
    <div class="sub">Enter your nickname to join the lobby.</div>
    <input id="nickInp" maxlength="16" placeholder="Your nickname" autocomplete="off">
    <div id="errBox" class="err"></div>
    <button id="joinBtn" class="primary" type="button" onclick="join()">Join quiz</button>
  </div>
</div>
<script>
var params = new URLSearchParams(location.search);
var session = params.get('s') || '';
var nick = localStorage.getItem('sagot_nick_' + session) || '';
var token = localStorage.getItem('sagot_tok_' + session) || '';
var joined = false;

var inp = document.getElementById('nickInp');
if (inp && nick) inp.value = nick;

function showErr(msg) {
  var box = document.getElementById('errBox');
  if (box) box.textContent = msg || '';
}

function join() {
  var inp = document.getElementById('nickInp');
  var btn = document.getElementById('joinBtn');
  var val = (inp ? inp.value : nick).trim();
  if (!val) { showErr('Enter your nickname first.'); return; }
  showErr('');
  if (btn) { btn.disabled = true; btn.textContent = 'Joining...'; }

  var url = '/api/join?s=' + encodeURIComponent(session) +
            '&nick=' + encodeURIComponent(val) +
            '&token=' + encodeURIComponent(token);

  fetch(url)
    .then(function(r) { return r.json(); })
    .then(function(res) {
      if (btn) { btn.disabled = false; btn.textContent = 'Join quiz'; }
      if (res.t === 'error') {
        var map = {
          session: 'Session mismatch. Scan the QR code again.',
          nick: 'Invalid nickname.',
          taken: 'Nickname already taken. Pick another.',
          started: 'Quiz has already started.',
          full: 'Lobby is full.'
        };
        showErr(map[res.code] || 'Could not join.');
      } else {
        nick = res.nick;
        token = res.token;
        joined = true;
        localStorage.setItem('sagot_nick_' + session, nick);
        localStorage.setItem('sagot_tok_' + session, token);
        poll();
      }
    })
    .catch(function(e) {
      if (btn) { btn.disabled = false; btn.textContent = 'Join quiz'; }
      showErr('Could not reach host. Check Wi-Fi/hotspot.');
    });
}

function answer(q, choice) {
  var url = '/api/answer?nick=' + encodeURIComponent(nick) +
            '&token=' + encodeURIComponent(token) +
            '&q=' + q + '&choice=' + choice;
  fetch(url).then(function(r) { return r.json(); }).then(renderState).catch(function() {});
}

function renderState(s) {
  var app = document.getElementById('app');
  if (s.t === 'lobby_info') {
    var titleEl = document.getElementById('quizTitle');
    if (titleEl && s.quiz) titleEl.textContent = s.quiz;
    return;
  }
  if (s.t === 'ended') {
    app.innerHTML = '<div class="card"><h1>Session ended</h1><div class="sub">The host closed this quiz session.</div></div>';
    return;
  }
  if (s.t === 'lobby') {
    app.innerHTML =
      '<div class="card" style="text-align:center">' +
        '<div class="pill">You\'re in!</div>' +
        '<h1 style="margin-top:12px">' + s.nick + '</h1>' +
        '<div class="sub">Waiting for the host to start the quiz... (' + s.players + ' joined)</div>' +
      '</div>';
    return;
  }
  if (s.t === 'question') {
    var letters = ['A', 'B', 'C', 'D'];
    var sec = Math.ceil((s.remainingMs || 0) / 1000);
    var btns = '';
    for (var i = 0; i < s.choices.length; i++) {
      var picked = (s.choice === i) ? ' picked' : '';
      var dis = (s.choice >= 0) ? ' disabled' : '';
      btns += '<button class="choice' + picked + '"' + dis + ' onclick="answer(' + s.index + ',' + i + ')">' +
              '<span class="badge">' + letters[i] + '</span><span>' + s.choices[i] + '</span></button>';
    }
    var lockMsg = (s.choice >= 0) ? '<div class="sub" style="text-align:center">Answer locked in! Waiting for timer...</div>' : '';
    app.innerHTML =
      '<div class="card">' +
        '<div class="sub">Question ' + (s.index + 1) + ' of ' + s.total + ' &middot; <b>' + sec + 's left</b></div>' +
        '<h1 style="margin-top:8px;font-size:21px">' + s.text + '</h1>' +
      '</div>' + btns + lockMsg;
    return;
  }
  if (s.t === 'closed') {
    var title = s.timedOut ? "Time's up!" : (s.correct ? 'Correct! +' + s.points : 'Incorrect');
    app.innerHTML =
      '<div class="card" style="text-align:center">' +
        '<h1>' + title + '</h1>' +
        '<div class="sub" style="margin-top:8px">Total score: <b>' + s.score + '</b> &middot; Place: <b>#' + s.place + ' of ' + s.players + '</b></div>' +
      '</div>';
    return;
  }
  if (s.t === 'final') {
    app.innerHTML =
      '<div class="card" style="text-align:center">' +
        '<div style="font-size:48px">&#127942;</div>' +
        '<h1>Quiz complete!</h1>' +
        '<div class="sub" style="margin-top:6px">You finished <b>#' + s.place + ' of ' + s.players + '</b></div>' +
        '<h1 style="margin-top:12px">' + s.score + ' pts</h1>' +
        '<div class="sub">' + s.correct + ' of ' + s.totalQuestions + ' correct</div>' +
      '</div>';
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
