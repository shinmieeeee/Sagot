package com.sagot.quiz

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.sagot.quiz.data.Quiz
import com.sagot.quiz.data.QuizRepository
import com.sagot.quiz.net.HostService
import com.sagot.quiz.net.HostSession
import com.sagot.quiz.net.NetUtil
import com.sagot.quiz.net.PlayerClient
import kotlinx.coroutines.launch
import kotlin.random.Random

sealed interface Screen {
    data object Home : Screen
    data object MyQuizzes : Screen
    data class Editor(val quizId: String?) : Screen
    data class NetworkSetup(val quizId: String) : Screen
    data object HostFlow : Screen
    data object JoinScan : Screen
    data object Nickname : Screen
    data object PlayerFlow : Screen
}

data class JoinTarget(val host: String, val port: Int, val session: String, val quiz: String)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = QuizRepository(app)
    private val prefs = app.getSharedPreferences("sagot_prefs", 0)

    var screen by mutableStateOf<Screen>(Screen.Home)
        private set
    var quizzes by mutableStateOf(repo.load())
        private set

    // hosting
    var host by mutableStateOf<HostSession?>(null)
        private set
    var hostAddress by mutableStateOf("")
        private set

    // joining
    val player = PlayerClient(app)
    var joinTarget by mutableStateOf<JoinTarget?>(null)
        private set
    var joining by mutableStateOf(false)
        private set
    var joinError by mutableStateOf<String?>(null)
        private set
    var nickname by mutableStateOf(prefs.getString("nick", "") ?: "")

    var confirmExit by mutableStateOf(false)

    // ------------------------------------------------------------------ navigation

    fun go(s: Screen) {
        screen = s
    }

    fun back() {
        when (screen) {
            Screen.Home -> Unit
            Screen.MyQuizzes -> screen = Screen.Home
            is Screen.Editor -> screen = Screen.MyQuizzes
            is Screen.NetworkSetup -> screen = Screen.MyQuizzes
            Screen.JoinScan -> screen = Screen.Home
            Screen.Nickname -> screen = Screen.JoinScan
            Screen.HostFlow -> {
                if (host?.ui?.value?.phase == HostSession.Phase.FINISHED) endHost() else confirmExit = true
            }
            Screen.PlayerFlow -> {
                val p = player.state.value.phase
                if (p == PlayerClient.Phase.FINAL || p == PlayerClient.Phase.ENDED) leavePlayer() else confirmExit = true
            }
        }
    }

    // ------------------------------------------------------------------ quizzes

    fun saveQuiz(quiz: Quiz) {
        val list = quizzes.toMutableList()
        val i = list.indexOfFirst { it.id == quiz.id }
        if (i >= 0) list[i] = quiz else list.add(quiz)
        quizzes = list
        repo.save(list)
    }

    fun deleteQuiz(id: String) {
        quizzes = quizzes.filterNot { it.id == id }
        repo.save(quizzes)
    }

    // ------------------------------------------------------------------ hosting

    /** Returns null on success or an error code ("no_network", "port"). */
    fun createSession(quizId: String): String? {
        val quiz = quizzes.firstOrNull { it.id == quizId } ?: return "missing"
        val address = NetUtil.localIpv4() ?: return "no_network"
        val session = HostSession(getApplication(), quiz, "SG-" + Random.nextInt(1000, 10000))
        if (!session.start()) return "port"
        host = session
        hostAddress = address
        HostService.start(getApplication())
        screen = Screen.HostFlow
        return null
    }

    fun cancelHost() {
        host?.cancel()
        finishHostCleanup()
    }

    fun endHost() {
        host?.stop()
        finishHostCleanup()
    }

    private fun finishHostCleanup() {
        host = null
        HostService.stop(getApplication())
        confirmExit = false
        screen = Screen.Home
    }

    // ------------------------------------------------------------------ joining

    /** Handles a scanned QR payload. Returns false if it is not a Sagot code. */
    fun onScanned(raw: String): Boolean {
        val uri = try {
            Uri.parse(raw)
        } catch (e: Exception) {
            return false
        }
        val h: String
        val p: Int
        val s: String
        if (uri.scheme == "sagot" && uri.host == "join") {
            h = uri.getQueryParameter("h") ?: return false
            p = uri.getQueryParameter("p")?.toIntOrNull() ?: return false
            s = uri.getQueryParameter("s") ?: return false
        } else if (uri.scheme == "http" || uri.scheme == "https") {
            h = uri.host ?: return false
            p = if (uri.port > 0) uri.port else 8080
            s = uri.getQueryParameter("s") ?: return false
        } else {
            return false
        }
        if (screen != Screen.JoinScan) return true
        joinTarget = JoinTarget(h, p, s, uri.getQueryParameter("q") ?: "")
        joinError = null
        screen = Screen.Nickname
        return true
    }

    /** Manual fallback when the camera is unavailable. [address] is "ip" or "ip:port". */
    fun manualTarget(address: String, session: String): Boolean {
        val parts = address.trim().split(":")
        val ip = parts[0].trim()
        val port = if (parts.size > 1) parts[1].trim().toIntOrNull() else 8080
        val code = session.trim().uppercase()
        if (ip.isEmpty() || port == null || code.isEmpty()) return false
        joinTarget = JoinTarget(ip, port, code, "")
        joinError = null
        screen = Screen.Nickname
        return true
    }

    fun join(nick: String) {
        val t = joinTarget ?: return
        val n = nick.trim()
        if (n.isEmpty() || joining) return
        nickname = n
        prefs.edit().putString("nick", n).apply()
        joining = true
        joinError = null
        viewModelScope.launch {
            val err = player.join(t.host, t.port, t.session, n)
            joining = false
            if (err == null) screen = Screen.PlayerFlow else joinError = err
        }
    }

    fun leavePlayer(goTo: Screen = Screen.Home) {
        player.leave()
        confirmExit = false
        screen = goTo
    }

    override fun onCleared() {
        host?.stop()
        player.leave()
        super.onCleared()
    }
}
