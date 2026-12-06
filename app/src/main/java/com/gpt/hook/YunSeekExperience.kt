package com.gpt.hook

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Api
import androidx.compose.material.icons.outlined.ArrowForward
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Divider
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.launch

private val YunBlue = Color(0xFF3478F6)
private val YunMuted = Color(0xFF7A7F87)

@Composable
internal fun YunSeekBottomBar(selected: Int, onSelect: (Int) -> Unit) {
    val entries = listOf(
        Triple("首页", Icons.Outlined.AutoAwesome, 0),
        Triple("聊天", Icons.Outlined.ChatBubbleOutline, 1),
        Triple("逆向", Icons.Outlined.Code, 2),
        Triple("API", Icons.Outlined.Api, 3),
        Triple("设置", Icons.Outlined.Settings, 4)
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 9.dp)
            .shadow(8.dp, RoundedCornerShape(30.dp))
            .clip(RoundedCornerShape(30.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f), RoundedCornerShape(30.dp))
            .padding(5.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        entries.forEachIndexed { index, entry ->
            val active = selected == index
            val bg by animateColorAsState(
                if (active) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                tween(150), label = "navPill"
            )
            val tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(24.dp))
                    .background(bg)
                    .clickable { onSelect(entry.third) }
                    .padding(vertical = 7.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Icon(entry.second, contentDescription = entry.first, tint = tint, modifier = Modifier.size(21.dp))
                Text(entry.first, fontSize = 10.sp, color = tint, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}

private data class PromptEntry(val id: String, val title: String, val category: String, val content: String)

@Composable
internal fun ChatHubScreen(
    context: Context,
    conversations: List<ConversationItem>,
    conversationError: String?,
    onRefreshSessions: () -> Unit,
    onCreateConversation: (String) -> Unit,
    onDeleteConversation: (String) -> Unit,
    onExportConversation: (String) -> Unit,
    onLoadConversation: suspend (String) -> String,
    onOpenTools: () -> Unit,
    onOpenReverse: () -> Unit
) {
    val prefs = remember { context.getSharedPreferences("dsh_gpt_workspace", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    var conversationDetail by remember { mutableStateOf<String?>(null) }
    var conversationDetailError by remember { mutableStateOf<String?>(null) }
    var pendingDeleteConversation by remember { mutableStateOf<ConversationItem?>(null) }
    var pendingDeletePrompt by remember { mutableStateOf<PromptEntry?>(null) }
    var showNewConversation by remember { mutableStateOf(false) }
    var newConversationTitle by remember { mutableStateOf("") }
    var prompts by remember {
        mutableStateOf(runCatching {
            val stored = prefs.getString("prompts", null)
            if (stored == null) {
                val defaults = listOf(
                    PromptEntry("builtin-general", "先澄清再解决", "通用", "先准确复述目标与约束。缺少关键信息时只问一个最重要的问题；信息足够时直接给出可执行结果，并明确事实、推断与不确定项。"),
                    PromptEntry("builtin-research", "证据驱动研究", "研究", "围绕问题寻找一手资料和高可信来源。区分已证实事实、来源观点和推断；对冲突证据进行比较，不编造引用，最后给出结论与仍待验证的问题。"),
                    PromptEntry("builtin-code-review", "严格代码审查", "代码审查", "按正确性、安全性、兼容性、性能和可维护性审查代码。优先报告可复现的问题，给出文件位置、触发条件、影响和最小修复方案；不要把风格偏好当成缺陷。"),
                    PromptEntry("builtin-debug", "系统化故障定位", "代码审查", "从实际错误和运行证据出发，建立最短复现路径。先排除环境、配置和依赖问题，再定位代码根因；每次只改变必要变量，修复后运行针对性回归测试。"),
                    PromptEntry("builtin-writing", "清晰专业写作", "写作", "使用准确、自然、结构清晰的语言。删除空话和重复表达，保留必要细节；根据目标读者调整术语和语气，不添加未经提供或验证的事实。"),
                    PromptEntry("builtin-translation", "忠实自然翻译", "翻译", "准确传达原文含义、语气、上下文和专业术语。不要擅自增删信息；遇到歧义时结合上下文处理，确实无法判断时标注歧义。")
                )
                val array = JSONArray()
                defaults.forEach { item ->
                    array.put(JSONObject().put("id", item.id).put("title", item.title).put("category", item.category).put("content", item.content))
                }
                prefs.edit().putString("prompts", array.toString()).apply()
                defaults
            } else {
                val array = JSONArray(stored)
                (0 until array.length()).mapNotNull { i ->
                    array.optJSONObject(i)?.let { PromptEntry(it.optString("id"), it.optString("title"), it.optString("category"), it.optString("content")) }
                }
            }
        }.getOrDefault(emptyList()))
    }
    var query by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf("全部") }
    var sessionQuery by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf(prefs.getString("draft", "") ?: "") }
    var editorTitle by remember { mutableStateOf("") }
    var editorCategory by remember { mutableStateOf("通用") }
    var editorContent by remember { mutableStateOf("") }
    var editingId by remember { mutableStateOf<String?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var showDraft by remember { mutableStateOf(false) }
    var systemPrompt by remember { mutableStateOf(prefs.getString("system_prompt", "") ?: "") }
    var showSystemPrompt by remember { mutableStateOf(false) }
    val categories = listOf("全部", "通用", "代码审查", "写作", "翻译", "我的") +
        prompts.map { it.category }.filter { it !in setOf("通用", "代码审查", "写作", "翻译", "我的") }.distinct().sorted()
    val filtered = prompts.filter {
        (selectedCategory == "全部" || it.category == selectedCategory) &&
            (query.isBlank() || it.title.contains(query, true) || it.category.contains(query, true) || it.content.contains(query, true))
    }

    fun persistPrompts(next: List<PromptEntry>) {
        prompts = next
        val array = JSONArray()
        next.forEach { item ->
            array.put(JSONObject().put("id", item.id).put("title", item.title).put("category", item.category).put("content", item.content))
        }
        prefs.edit().putString("prompts", array.toString()).apply()
    }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 18.dp, end = 18.dp, top = 18.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("聊天工作台", fontSize = 29.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
                Text("把常用提示词、草稿和工具集中在一起", color = YunMuted, fontSize = 13.sp)
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HubMetric("提示词", prompts.size.toString(), Modifier.weight(1f))
                HubMetric("会话", conversations.size.toString(), Modifier.weight(1f))
                HubMetric("草稿", if (draft.isBlank()) "空" else "已保存", Modifier.weight(1f))
            }
        }
        item {
            FeatureCard(
                title = "新建提示词",
                subtitle = "添加一条提示词到本地分类库",
                icon = Icons.Outlined.Add,
                trailing = "${prompts.size} 条",
                onClick = { showEditor = true; editingId = null; editorTitle = ""; editorCategory = "通用"; editorContent = "" }
            )
        }
        item {
            FeatureCard("自定义系统提示词", "管理本地附加提示词草稿；宿主注入链路待接入", Icons.Outlined.Tune, if (systemPrompt.isBlank()) "未设置" else "已保存") {
                showSystemPrompt = true
            }
        }
        item {
            SectionLabel("最近会话")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("本地 Gateway 会话", color = YunMuted, fontSize = 11.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { showNewConversation = true }) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(15.dp))
                    Text("新建")
                }
                TextButton(onClick = onRefreshSessions) {
                    Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                    Text("刷新")
                }
            }
            OutlinedTextField(
                value = sessionQuery,
                onValueChange = { sessionQuery = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("搜索会话标题或模型") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                shape = RoundedCornerShape(16.dp)
            )
        }
        if (!conversationError.isNullOrBlank()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                ) {
                    Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("会话同步失败", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onErrorContainer)
                        Text(conversationError, fontSize = 12.sp, color = MaterialTheme.colorScheme.onErrorContainer)
                    }
                }
            }
        }
        val filteredSessions = conversations.filter {
            sessionQuery.isBlank() || it.title.contains(sessionQuery, true) || it.model.contains(sessionQuery, true)
        }
        if (filteredSessions.isEmpty()) {
            item {
                EmptyPanel(
                    if (conversationError.isNullOrBlank()) "暂无本地会话" else "会话暂不可用",
                    conversationError ?: "通过本地 Gateway 创建的会话会显示在这里。确认 API 接入已配置后可刷新。"
                )
            }
        } else {
            items(filteredSessions, key = { "conversation-${it.id}" }) { conversation ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Row(
                        modifier = Modifier.padding(start = 15.dp, end = 7.dp, top = 11.dp, bottom = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(conversation.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${conversation.model} · ${conversation.updatedAt.take(16)}",
                                color = YunMuted,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(onClick = {
                            scope.launch {
                                runCatching { onLoadConversation(conversation.id) }
                                    .onSuccess { conversationDetail = it; conversationDetailError = null }
                                    .onFailure { conversationDetailError = it.message ?: "读取会话失败" }
                            }
                        }) {
                            Icon(Icons.Outlined.Visibility, contentDescription = "查看会话")
                        }
                        IconButton(onClick = { onExportConversation(conversation.id) }) {
                            Icon(Icons.Outlined.ContentCopy, contentDescription = "导出会话")
                        }
                        IconButton(onClick = { pendingDeleteConversation = conversation }) {
                            Icon(Icons.Outlined.Delete, contentDescription = "删除会话")
                        }
                    }
                }
            }
        }
        item {
            SectionLabel("提示词库")
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                categories.forEach { category ->
                    FilterChip(
                        selected = selectedCategory == category,
                        onClick = { selectedCategory = category },
                        label = { Text(category) }
                    )
                }
            }
            OutlinedTextField(
                value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth(),
                singleLine = true, label = { Text("搜索提示词") }, leadingIcon = { Icon(Icons.Outlined.Search, null) },
                shape = RoundedCornerShape(16.dp)
            )
        }
        if (filtered.isNotEmpty()) {
            items(filtered, key = { it.id }) { prompt ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(prompt.title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                                Text(prompt.category, color = YunMuted, fontSize = 11.sp)
                            }
                            IconButton(onClick = {
                                editingId = prompt.id; editorTitle = prompt.title; editorCategory = prompt.category; editorContent = prompt.content; showEditor = true
                            }) { Icon(Icons.Outlined.Edit, contentDescription = "编辑") }
                            IconButton(onClick = { pendingDeletePrompt = prompt }) { Icon(Icons.Outlined.Delete, contentDescription = "删除") }
                            IconButton(onClick = {
                                val nextDraft = if (draft.isBlank()) prompt.content else "$draft\n\n${prompt.content}"
                                draft = nextDraft
                                prefs.edit().putString("draft", nextDraft).apply()
                                Toast.makeText(context, "提示词已填入草稿箱", Toast.LENGTH_SHORT).show()
                            }) { Icon(Icons.Outlined.ArrowDownward, contentDescription = "填入草稿") }
                            IconButton(onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText(prompt.title, prompt.content))
                                Toast.makeText(context, "提示词已复制", Toast.LENGTH_SHORT).show()
                            }) { Icon(Icons.Outlined.ContentCopy, contentDescription = "复制") }
                        }
                        Text(prompt.content, maxLines = 3, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                    }
                }
            }
        } else {
            item { EmptyPanel("还没有匹配的提示词", "点击上方“新建提示词”创建第一条提示词。") }
        }
        item {
            FeatureCard("草稿箱", "自动保存当前编辑内容，重新打开后继续", Icons.Outlined.Edit, if (draft.isBlank()) "新建" else "已保存") { showDraft = true }
        }
        item {
            FeatureCard("工具中心", "MCP 工具、网页读取和调用历史", Icons.Outlined.Extension, "打开") { onOpenTools() }
        }
        item {
            FeatureCard("逆向工作台", "Hook 状态、DEX 类发现和运行诊断", Icons.Outlined.BugReport, "打开") { onOpenReverse() }
        }
    }

    if (pendingDeletePrompt != null) {
        val target = pendingDeletePrompt!!
        AlertDialog(
            onDismissRequest = { pendingDeletePrompt = null },
            title = { Text("删除提示词？") },
            text = { Text("确定删除“${target.title}”？此操作不可撤销。") },
            confirmButton = {
                TextButton(onClick = {
                    persistPrompts(prompts.filterNot { it.id == target.id })
                    pendingDeletePrompt = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { pendingDeletePrompt = null }) { Text("取消") } }
        )
    }

    if (showNewConversation) {
        AlertDialog(
            onDismissRequest = { showNewConversation = false },
            title = { Text("新建本地会话") },
            text = {
                OutlinedTextField(
                    value = newConversationTitle,
                    onValueChange = { newConversationTitle = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("会话标题") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (newConversationTitle.isNotBlank()) {
                        onCreateConversation(newConversationTitle.trim())
                        newConversationTitle = ""
                        showNewConversation = false
                    }
                }) { Text("创建") }
            },
            dismissButton = {
                TextButton(onClick = { showNewConversation = false }) { Text("取消") }
            }
        )
    }

    if (pendingDeleteConversation != null) {
        val target = pendingDeleteConversation!!
        AlertDialog(
            onDismissRequest = { pendingDeleteConversation = null },
            title = { Text("删除本地会话？") },
            text = { Text("将删除“${target.title}”及其本地保存的消息记录。此操作不可撤销。") },
            confirmButton = {
                TextButton(onClick = {
                    onDeleteConversation(target.id)
                    pendingDeleteConversation = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteConversation = null }) { Text("取消") }
            }
        )
    }

    if (conversationDetail != null || conversationDetailError != null) {
        AlertDialog(
            onDismissRequest = { conversationDetail = null; conversationDetailError = null },
            title = { Text("会话详情") },
            text = {
                Box(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    Text(
                        conversationDetailError ?: conversationDetail.orEmpty(),
                        fontSize = 11.sp,
                        color = if (conversationDetailError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                    )
                }
            },
            confirmButton = {
                Row {
                    if (conversationDetail != null) {
                        TextButton(onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("dsh-conversation.json", conversationDetail.orEmpty()))
                            Toast.makeText(context, "会话详情 JSON 已复制", Toast.LENGTH_SHORT).show()
                        }) { Text("复制 JSON") }
                    }
                    TextButton(onClick = { conversationDetail = null; conversationDetailError = null }) { Text("关闭") }
                }
            }
        )
    }

    if (showEditor) {
        AlertDialog(
            onDismissRequest = { showEditor = false },
            title = { Text(if (editingId == null) "新建提示词" else "编辑提示词") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    OutlinedTextField(editorTitle, { editorTitle = it }, label = { Text("名称") }, singleLine = true)
                    OutlinedTextField(editorCategory, { editorCategory = it }, label = { Text("分类") }, singleLine = true)
                    OutlinedTextField(editorContent, { editorContent = it }, label = { Text("提示词内容") }, minLines = 4)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val title = editorTitle.trim()
                    val category = editorCategory.trim().ifBlank { "通用" }
                    if (title.isBlank() || editorContent.isBlank()) {
                        Toast.makeText(context, "名称和提示词内容不能为空", Toast.LENGTH_SHORT).show()
                    } else if (title.length > 120 || category.length > 60 || editorContent.length > 100_000) {
                        Toast.makeText(context, "名称最多 120 字、分类最多 60 字、内容最多 100 KB", Toast.LENGTH_LONG).show()
                    } else {
                        val id = editingId ?: java.util.UUID.randomUUID().toString()
                        val item = PromptEntry(id, title, category, editorContent)
                        persistPrompts(if (editingId == null) prompts + item else prompts.map { if (it.id == id) item else it })
                        showEditor = false
                    }
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { showEditor = false }) { Text("取消") } }
        )
    }

    if (showSystemPrompt) {
        AlertDialog(
            onDismissRequest = { showSystemPrompt = false },
            title = { Text("自定义系统提示词") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("这里只保存你自己的附加提示词，不代表读取或覆盖 ChatGPT 服务端系统提示词。当前版本先提供编辑与本地保存界面，实际注入接线后续完成。", color = YunMuted, fontSize = 12.sp)
                    OutlinedTextField(systemPrompt, { systemPrompt = it }, modifier = Modifier.fillMaxWidth(), minLines = 5, label = { Text("本地附加提示词") })
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (systemPrompt.length > 200_000) {
                        Toast.makeText(context, "本地附加提示词最多 200 KB", Toast.LENGTH_LONG).show()
                    } else {
                        prefs.edit().putString("system_prompt", systemPrompt).apply()
                        showSystemPrompt = false
                        Toast.makeText(context, "本地提示词已保存", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("保存") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        systemPrompt = ""
                        prefs.edit().remove("system_prompt").apply()
                        showSystemPrompt = false
                        Toast.makeText(context, "本地附加提示词已清空", Toast.LENGTH_SHORT).show()
                    }) { Text("清空") }
                    TextButton(onClick = { showSystemPrompt = false }) { Text("取消") }
                }
            }
        )
    }

    if (showDraft) {
        AlertDialog(
            onDismissRequest = { showDraft = false },
            title = { Text("草稿箱") },
            text = {
                OutlinedTextField(
                    value = draft, onValueChange = { draft = it; prefs.edit().putString("draft", it).apply() },
                    modifier = Modifier.fillMaxWidth(), minLines = 5, label = { Text("草稿内容（自动保存到本机）") }
                )
            },
            confirmButton = { TextButton(onClick = { showDraft = false }) { Text("完成") } },
            dismissButton = { TextButton(onClick = { draft = ""; prefs.edit().remove("draft").apply(); showDraft = false }) { Text("清空") } }
        )
    }
}

@Composable
internal fun SettingsHubScreen(
    context: Context,
    dark: Boolean,
    onDarkChange: (Boolean) -> Unit,
    onOpenReverse: () -> Unit,
    onOpenApi: () -> Unit,
    onOpenTools: () -> Unit
) {
    val prefs = remember { context.getSharedPreferences("dsh_gpt_workspace", Context.MODE_PRIVATE) }
    var hideRecents by remember { mutableStateOf(prefs.getBoolean("hide_recents", true)) }
    var showAbout by remember { mutableStateOf(false) }
    var showDataCenter by remember { mutableStateOf(false) }
    var showImportConfirm by remember { mutableStateOf(false) }
    var settingsQuery by remember { mutableStateOf("") }
    val query = settingsQuery.trim()
    val showAppearance = query.isBlank() || listOf("外观", "主题", "深色").any { it.contains(query, true) || query.contains(it, true) }
    val showPrivacy = query.isBlank() || listOf("隐私", "锁", "防窥", "截屏", "日志").any { it.contains(query, true) || query.contains(it, true) }
    val showData = query.isBlank() || listOf("数据", "备份", "导入", "导出", "关于", "维护").any { it.contains(query, true) || query.contains(it, true) }
    val showConnections = query.isBlank() || listOf("API", "模型", "工具", "MCP", "逆向", "诊断").any { it.contains(query, true) || query.contains(it, true) }
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 18.dp, end = 18.dp, top = 18.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(13.dp)
    ) {
        item {
            Text("设置中心", fontSize = 29.sp, fontWeight = FontWeight.Bold)
            Text("外观、隐私、数据与运行维护", color = YunMuted, fontSize = 13.sp)
            OutlinedTextField(
                value = settingsQuery,
                onValueChange = { settingsQuery = it },
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                singleLine = true,
                label = { Text("搜索设置与功能") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                shape = RoundedCornerShape(16.dp)
            )
        }
        if (showAppearance) item {
            SectionLabel("外观")
            SettingRow(Icons.Outlined.Palette, "深色模式", "切换应用外观", trailing = {
                Switch(checked = dark, onCheckedChange = onDarkChange)
            })
        }
        if (showPrivacy) item {
            SectionLabel("隐私保护")
            SettingRow(Icons.Outlined.Lock, "本地访问锁", "设备凭据验证尚未接入", trailing = {
                Text("待接入", color = YunMuted, fontSize = 11.sp)
            })
            SettingRow(Icons.Outlined.Shield, "后台隐藏预览与防截屏", "启用 Android FLAG_SECURE", trailing = {
                Switch(checked = hideRecents, onCheckedChange = { enabled ->
                    hideRecents = enabled
                    prefs.edit().putBoolean("hide_recents", enabled).apply()
                    val window = (context as? android.app.Activity)?.window
                    if (enabled) window?.setFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE, android.view.WindowManager.LayoutParams.FLAG_SECURE)
                    else window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                })
            })
            SettingRow(Icons.Outlined.BugReport, "日志脱敏", "需要接入日志输出层，当前不提供虚假开关", trailing = {
                Text("待接入", color = YunMuted, fontSize = 11.sp)
            })
        }
        if (showData) item {
            SectionLabel("数据与维护")
            FeatureCard("数据中心", "通过剪贴板导出或恢复本地工作区 JSON", Icons.Outlined.Backup, "打开") {
                showDataCenter = true
            }
            FeatureCard("关于 DSH-GPT", "版本、开源声明与适配信息", Icons.Outlined.CheckCircle, "查看") { showAbout = true }
        }
        if (showConnections) item {
            SectionLabel("连接与开发")
            FeatureCard("API 与模型", "上游凭证、模型选择、请求参数和网关状态", Icons.Outlined.Api, "打开", onOpenApi)
            FeatureCard("工具中心", "MCP 工具目录、调用参数与执行历史", Icons.Outlined.Extension, "打开", onOpenTools)
            FeatureCard("逆向工作台", "Hook 状态、DEX 类发现和运行时证据", Icons.Outlined.Code, "打开", onOpenReverse)
        }
    }
    if (showAbout) {
        AlertDialog(
            onDismissRequest = { showAbout = false },
            title = { Text("DSH-GPT") },
            text = { Text("以 YunSeek 的简洁分组式界面为参照，面向 ChatGPT Android 的独立增强与诊断工具。当前为 UI 第一阶段，部分设置入口尚未连接到底层能力。") },
            confirmButton = { TextButton(onClick = { showAbout = false }) { Text("知道了") } }
        )
    }

    if (showImportConfirm) {
        AlertDialog(
            onDismissRequest = { showImportConfirm = false },
            title = { Text("确认覆盖本地工作区？") },
            text = { Text("将从剪贴板读取 DSH-GPT 备份，并覆盖当前提示词库、草稿和附加系统提示词。此操作不可自动撤销。") },
            confirmButton = {
                TextButton(onClick = {
                    runCatching {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val raw = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                        require(raw.isNotBlank()) { "剪贴板为空" }
                        require(raw.length <= 2_000_000) { "备份超过 2 MB，拒绝导入" }
                        val payload = JSONObject(raw)
                        require(payload.optString("schema") == "dsh-gpt-workspace-v1") { "不支持的备份格式" }
                        val prompts = payload.optString("prompts", "[]")
                        val promptArray = JSONArray(prompts)
                        require(promptArray.length() <= 500) { "提示词数量超过 500 条" }
                        val ids = mutableSetOf<String>()
                        for (index in 0 until promptArray.length()) {
                            val item = promptArray.optJSONObject(index) ?: throw IllegalArgumentException("提示词数据格式错误")
                            val id = item.optString("id")
                            val title = item.optString("title")
                            val category = item.optString("category", "通用")
                            val content = item.optString("content")
                            require(id.isNotBlank() && ids.add(id)) { "提示词 ID 缺失或重复" }
                            require(title.isNotBlank() && title.length <= 120) { "提示词标题无效或过长" }
                            require(category.length <= 60) { "提示词分类过长" }
                            require(content.isNotBlank() && content.length <= 100_000) { "提示词内容为空或超过 100 KB" }
                        }
                        val draft = payload.optString("draft", "")
                        val systemPrompt = payload.optString("system_prompt", "")
                        require(draft.length <= 200_000 && systemPrompt.length <= 200_000) { "草稿或系统提示词超过 200 KB" }
                        prefs.edit()
                            .putString("prompts", prompts)
                            .putString("draft", draft)
                            .putString("system_prompt", systemPrompt)
                            .apply()
                        Toast.makeText(context, "工作区数据已恢复；重新进入聊天页刷新", Toast.LENGTH_SHORT).show()
                        showImportConfirm = false
                    }.onFailure {
                        Toast.makeText(context, "导入失败：${it.message ?: "备份格式无效"}", Toast.LENGTH_LONG).show()
                    }
                }) { Text("确认覆盖", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showImportConfirm = false }) { Text("取消") }
            }
        )
    }

    if (showDataCenter) {
        AlertDialog(
            onDismissRequest = { showDataCenter = false },
            title = { Text("本地数据中心") },
            text = { Text("导出内容包括提示词库、草稿和自定义系统提示词。导入会覆盖这三项本地工作区数据。请先备份当前内容。") },
            confirmButton = {
                TextButton(onClick = {
                    val payload = JSONObject()
                        .put("schema", "dsh-gpt-workspace-v1")
                        .put("prompts", prefs.getString("prompts", "[]") ?: "[]")
                        .put("draft", prefs.getString("draft", "") ?: "")
                        .put("system_prompt", prefs.getString("system_prompt", "") ?: "")
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("dsh-gpt-workspace.json", payload.toString(2)))
                    Toast.makeText(context, "工作区 JSON 已复制到剪贴板", Toast.LENGTH_SHORT).show()
                    showDataCenter = false
                }) { Text("导出") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        showDataCenter = false
                        showImportConfirm = true
                    }) { Text("从剪贴板导入") }
                    TextButton(onClick = { showDataCenter = false }) { Text("关闭") }
                }
            }
        )
    }

}

@Composable
private fun HubMetric(title: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier, shape = RoundedCornerShape(17.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, color = YunMuted, fontSize = 11.sp)
            Text(value, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun FeatureCard(title: String, subtitle: String, icon: androidx.compose.ui.graphics.vector.ImageVector, trailing: String = "", onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val color by animateColorAsState(if (pressed) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface, tween(90), label = "featureCard")
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(color)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 17.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, fontSize = 12.sp, color = YunMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (trailing.isNotBlank()) Text(trailing, color = YunMuted, fontSize = 12.sp)
        Icon(Icons.Outlined.ChevronRight, null, tint = YunMuted)
    }
}

@Composable
private fun SettingRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String, trailing: @Composable () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, RoundedCornerShape(22.dp)).padding(horizontal = 15.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, modifier = Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(subtitle, color = YunMuted, fontSize = 11.sp)
        }
        trailing()
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = YunMuted, modifier = Modifier.padding(start = 5.dp, bottom = 6.dp, top = 3.dp))
}

@Composable
private fun EmptyPanel(title: String, subtitle: String) {
    Column(
        modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, RoundedCornerShape(18.dp)).padding(22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(title, fontWeight = FontWeight.SemiBold)
        Text(subtitle, color = YunMuted, fontSize = 12.sp)
    }
}
