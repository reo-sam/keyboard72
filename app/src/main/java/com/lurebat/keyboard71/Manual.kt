package com.lurebat.keyboard71

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The manual: one text file, res/raw/manual.txt, with "# section" and "## topic" lines. */
object Manual {
    data class Topic(val section: String, val title: String, val text: String)

    fun parse(source: String): List<Topic> {
        val topics = ArrayList<Topic>()
        var section = ""
        for (line in source.lines().map { it.trim() }.filter { it.isNotEmpty() }) when {
            line.startsWith("## ") -> topics += Topic(section, line.substring(3), "")
            line.startsWith("# ") -> section = line.substring(2)
            else -> topics[topics.lastIndex] = topics.last().let { it.copy(text = (it.text + "\n" + line).trim()) }
        }
        return topics
    }

    /** The topics that hold every word of [query], those with it in the title first. */
    fun find(topics: List<Topic>, query: String): List<Topic> {
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        fun String.hasAll() = lowercase().let { text -> words.all { it in text } }
        return topics.filter { "${it.section} ${it.title} ${it.text}".hasAll() }.sortedByDescending { it.title.hasAll() }
    }
}

@Composable
internal fun ManualSheet(number: String, open: () -> Unit) {
    Sheet(number, "Manual") {
        DraftButton("Open manual", modifier = Modifier.fillMaxWidth()) { open() }
    }
}

/** The manual, a page of its own: sections that open on a tap, or what a search finds. */
@OptIn(ExperimentalMaterial3Api::class)  // text field colors
@Composable
internal fun ManualPage(number: String, back: () -> Unit) {
    val context = LocalContext.current
    val topics = remember {
        Manual.parse(context.resources.openRawResource(R.raw.manual).use { it.readBytes().decodeToString() }
            .replace("{app}", BuildConfig.APP_NAME))
    }
    var query by rememberSaveable { mutableStateOf("") }
    var open by rememberSaveable { mutableStateOf<String?>(topics.first().section) }
    BackLabel(back)
    Sheet(number, "Manual") {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            placeholder = { Mono("> search_", Draft.dim, 14.sp) },
            textStyle = TextStyle(color = Draft.ink, fontSize = 16.sp),
            shape = RoundedCornerShape(0.dp),
            colors = TextFieldDefaults.outlinedTextFieldColors(
                cursorColor = Draft.accent,
                focusedBorderColor = Draft.accent,
                unfocusedBorderColor = Draft.line,
                containerColor = Draft.paper,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        if (query.isNotBlank()) {
            val found = Manual.find(topics, query)
            if (found.isEmpty()) Mono("Nothing found. Try one shorter word.", Draft.dim, 12.sp, 0.3.sp)
            found.forEach { TopicText(it) }
        } else for ((section, inside) in topics.groupBy { it.section }) {
            val expanded = open == section
            Column(Modifier.fillMaxWidth().border(1.dp, if (expanded) Draft.accent else Draft.line.copy(alpha = 0.6f))) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { open = if (expanded) null else section }
                        .padding(horizontal = 10.dp, vertical = 12.dp),
                ) {
                    Mono(section.uppercase(), Draft.ink, 12.sp, 1.sp, FontWeight.Bold, modifier = Modifier.weight(1f))
                    Mono(if (expanded) "−" else "+", Draft.dim, 16.sp, 0.sp)
                }
                if (expanded) Column(Modifier.padding(horizontal = 10.dp)) { inside.forEach { TopicText(it) } }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun TopicText(topic: Manual.Topic) {
    Column(Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
        Mono(topic.title, Draft.accent, 13.sp, 0.3.sp, FontWeight.Bold)
        Spacer(Modifier.height(2.dp))
        Mono(topic.text, Draft.ink, 13.sp, 0.sp)
    }
}
