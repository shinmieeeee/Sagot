package com.sagot.quiz

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import com.sagot.quiz.ui.ConfirmDialog
import com.sagot.quiz.ui.EditorScreen
import com.sagot.quiz.ui.HomeScreen
import com.sagot.quiz.ui.HostFlow
import com.sagot.quiz.ui.MyQuizzesScreen
import com.sagot.quiz.ui.NetworkSetupScreen
import com.sagot.quiz.ui.NicknameScreen
import com.sagot.quiz.ui.PlayerFlow
import com.sagot.quiz.ui.SagotTheme
import com.sagot.quiz.ui.ScanScreen

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SagotTheme { AppRoot(vm) }
        }
    }
}

@Composable
private fun AppRoot(vm: AppViewModel) {
    BackHandler(enabled = vm.screen != Screen.Home) { vm.back() }

    when (val s = vm.screen) {
        Screen.Home -> HomeScreen(vm)
        Screen.MyQuizzes -> MyQuizzesScreen(vm)
        is Screen.Editor -> EditorScreen(vm, s.quizId)
        is Screen.NetworkSetup -> NetworkSetupScreen(vm, s.quizId)
        Screen.HostFlow -> HostFlow(vm)
        Screen.JoinScan -> ScanScreen(vm)
        Screen.Nickname -> NicknameScreen(vm)
        Screen.PlayerFlow -> PlayerFlow(vm)
    }

    if (vm.confirmExit) {
        val hosting = vm.screen == Screen.HostFlow
        ConfirmDialog(
            title = if (hosting) "End this session?" else "Leave this quiz?",
            text = if (hosting) "Players will be disconnected and the scores for this session are lost unless you export them."
            else "You can rejoin with the same nickname if the quiz is still running.",
            confirmLabel = if (hosting) "End session" else "Leave",
            onConfirm = { if (hosting) vm.cancelHost() else vm.leavePlayer() },
            onDismiss = { vm.confirmExit = false }
        )
    }
}
