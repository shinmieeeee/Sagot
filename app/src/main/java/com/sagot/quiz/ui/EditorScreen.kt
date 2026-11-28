package com.sagot.quiz.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sagot.quiz.AppViewModel
import com.sagot.quiz.data.Question
import com.sagot.quiz.data.Quiz

/** Editable copy of a question held in Compose state. */
private class EditQ(text: String = "", choices: List<String> = List(4) { "" }, correct: Int = 0, time: Int = 20) {
    var text by mutableStateOf(text)
    val choices = mutableStateListOf<String>().apply { addAll((choices + List(4) { "" }).take(4)) }
    var correct by mutableIntStateOf(correct)
    var time by mutableIntStateOf(time)
}

@Composable
fun EditorScreen(vm: AppViewModel, quizId: String?) {
    val existing = remember { vm.quizzes.firstOrNull { it.id == quizId } }
    var title by remember { mutableStateOf(existing?.title ?: "") }
    val qs = remember {
        mutableStateListOf<EditQ>().apply {
            if (existing != null) {
                existing.questions.forEach { add(EditQ(it.text, it.choices, it.correct, it.timeSec)) }
            } else {
                add(EditQ())
            }
        }
    }
    var idx by remember { mutableIntStateOf(0) }
    var errors by remember { mutableStateOf<List<String>>(emptyList()) }
    var confirmDelete by remember { mutableStateOf(false) }

    fun save() {
        val problems = mutableListOf<String>()
        var firstBad = -1
        if (title.isBlank()) problems += "Give your quiz a title."
        qs.forEachIndexed { i, q ->
            if (q.text.isBlank()) {
                problems += "Question ${i + 1} needs some text."
                if (firstBad < 0) firstBad = i
            }
            if (q.choices.any { it.isBlank() }) {
                problems += "Question ${i + 1}: fill in all four answer choices."
                if (firstBad < 0) firstBad = i
            }
        }
        errors = problems
        if (problems.isNotEmpty()) {
            if (firstBad >= 0) idx = firstBad
            return
        }
        vm.saveQuiz(
            Quiz(
                id = existing?.id ?: java.util.UUID.randomUUID().toString(),
                title = title.trim(),
                questions = qs.map { Question(text = it.text.trim(), choices = it.choices.map { c -> c.trim() }, correct = it.correct, timeSec = it.time) }
            )
        )
        vm.back()
    }

    val q = qs[idx.coerceIn(0, qs.lastIndex)]

    LightScreen(
        title = "Quiz editor",
        onBack = { vm.back() },
        trailing = {
            if (existing != null) {
                IconButton(onClick = { confirmDelete = true }) {
                    Icon(Icons.Filled.Delete, contentDescription = "Delete quiz", tint = C.Red)
                }
            }
        },
        bottom = {
            BigButton("Add question", onClick = {
                qs.add(EditQ(time = q.time))
                idx = qs.lastIndex
            }, style = BtnStyle.Soft, icon = Icons.Filled.Add)
            BigButton("Save quiz", onClick = { save() })
        }
    ) {
        Text("Quiz title", color = C.Muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        OutlinedTextField(
            value = title,
            onValueChange = { title = it.take(60) },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("e.g. Mobile Computing Review") }
        )
        Spacer(Modifier.height(12.dp))

        if (errors.isNotEmpty()) {
            Surface(shape = RoundedCornerShape(14.dp), color = Color(0xFFFDE8E8), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("Fix these before saving", color = C.Red, fontWeight = FontWeight.Bold)
                    errors.forEach { Text("• $it", color = C.Red, fontSize = 13.sp) }
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        AppCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Question ${idx + 1} of ${qs.size}",
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                    color = C.Ink,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { if (idx > 0) idx-- }, enabled = idx > 0) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous question")
                }
                IconButton(onClick = { if (idx < qs.lastIndex) idx++ }, enabled = idx < qs.lastIndex) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next question")
                }
                if (qs.size > 1) {
                    IconButton(onClick = {
                        qs.removeAt(idx)
                        idx = idx.coerceAtMost(qs.lastIndex)
                    }) { Icon(Icons.Filled.Delete, "Delete question", tint = C.Red) }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text("Question", color = C.Muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(
                value = q.text,
                onValueChange = { q.text = it.take(200) },
                minLines = 2,
                maxLines = 4,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(12.dp))
            Text("Answer choices (select the correct one)", color = C.Muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            for (i in 0 until 4) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(
                        selected = q.correct == i,
                        onClick = { q.correct = i },
                        colors = RadioButtonDefaults.colors(selectedColor = C.Green)
                    )
                    LetterBadge(('A' + i).toString(), C.Choice[i])
                    Spacer(Modifier.width(8.dp))
                    OutlinedTextField(
                        value = q.choices[i],
                        onValueChange = { q.choices[i] = it.take(80) },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = if (q.correct == i) C.Green else C.Blue,
                            unfocusedBorderColor = if (q.correct == i) C.Green else C.Border,
                            unfocusedContainerColor = if (q.correct == i) Color(0xFFEAFBF1) else Color.Transparent
                        )
                    )
                }
                Spacer(Modifier.height(6.dp))
            }
            Spacer(Modifier.height(6.dp))
            Text("Time limit", color = C.Muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(10, 20, 30).forEach { t ->
                    BigButton(
                        "$t s",
                        onClick = { q.time = t },
                        modifier = Modifier.weight(1f),
                        style = if (q.time == t) BtnStyle.Primary else BtnStyle.Soft,
                        height = 44.dp
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }

    if (confirmDelete) {
        ConfirmDialog(
            title = "Delete this quiz?",
            text = "\"${existing?.title}\" will be removed from this phone.",
            confirmLabel = "Delete",
            onConfirm = {
                existing?.let { vm.deleteQuiz(it.id) }
                confirmDelete = false
                vm.back()
            },
            onDismiss = { confirmDelete = false },
            dismissLabel = "Cancel"
        )
    }
}
