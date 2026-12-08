package com.laplacelist.android

import com.laplacelist.android.data.AiChatMsg
import com.laplacelist.android.data.AiMissingAttributesPrompt
import com.laplacelist.android.data.AiMissingCalendarAttributesPrompt
import com.laplacelist.android.data.AppJson
import com.laplacelist.android.data.BootstrapResponse
import com.laplacelist.android.data.LocalAiChatHistory
import com.laplacelist.android.data.LocalStateStore
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Pure-JVM tests for strictly local-only AI chat history serialization, atomic file persistence,
 * clearing behavior, and server/backup isolation.
 */
class LocalAiChatHistoryTest {

    private fun sampleRichHistory(): LocalAiChatHistory {
        val messages = listOf(
            AiChatMsg(
                id = "msg_u1",
                role = "user",
                text = "帮我安排明早 9 点项目评审，并把写发布说明加入待办"
            ),
            AiChatMsg(
                id = "msg_a1",
                role = "assistant",
                text = "已准备好创建任务，请先确认所属分组与四象限。",
                reasoning = "1. 检查现有清单与日历\n2. 发现任务缺少分组与四象限",
                executedActions = listOf("MCP:list_calendars", "MCP:list_tasks"),
                missingAttributes = AiMissingAttributesPrompt(
                    missingGroup = true,
                    missingQuadrant = true,
                    message = "请补充任务的分组和四象限",
                    pendingTaskSummary = "写发布说明（明天）"
                ),
                submittedAttributesSummary = "已补充属性 · 分组：工作 / 四象限：重要且紧急"
            ),
            AiChatMsg(
                id = "msg_a2",
                role = "assistant",
                text = "请选择该日程归属的日历本与类型。",
                missingCalendarAttributes = AiMissingCalendarAttributesPrompt(
                    target = "event",
                    missingCalendar = true,
                    missingCalendarType = true,
                    message = "请补充日程所属日历",
                    pendingSummary = "项目评审 · 09:00-10:00"
                )
            ),
            AiChatMsg(
                id = "msg_err",
                role = "assistant",
                text = "请求失败：HTTP 429 rate limited",
                isError = true
            )
        )

        val wireMessages = listOf(
            buildJsonObject {
                put("role", "user")
                put("content", "帮我安排明早 9 点项目评审，并把写发布说明加入待办")
            },
            buildJsonObject {
                put("role", "assistant")
                put("content", JsonNull)
                put(
                    "tool_calls",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("id", "call_001")
                                put("type", "function")
                                put(
                                    "function",
                                    buildJsonObject {
                                        put("name", "manage_calendar")
                                        put("arguments", """{"action":"list_calendars"}""")
                                    }
                                )
                            }
                        )
                    }
                )
            },
            buildJsonObject {
                put("role", "tool")
                put("tool_call_id", "call_001")
                put("name", "manage_calendar")
                put("content", """{"ok":true,"calendars":[{"id":"cal_default","name":"默认日历"}]}""")
            },
            buildJsonObject {
                put("role", "assistant")
                put("content", "## 安排确认\n\n已查询 **默认日历**。")
            }
        )

        return LocalAiChatHistory(messages = messages, wireMessages = wireMessages)
    }

    @Test
    fun localAiChatHistory_jsonRoundTripPreservesAllMessageAndWireFields() {
        val original = sampleRichHistory()
        val encoded = AppJson.encodeToString(original)
        val decoded = AppJson.decodeFromString<LocalAiChatHistory>(encoded)

        assertEquals(original, decoded)
        assertEquals(4, decoded.messages.size)
        assertEquals(4, decoded.wireMessages.size)

        val firstAssistant = decoded.messages[1]
        assertEquals("1. 检查现有清单与日历\n2. 发现任务缺少分组与四象限", firstAssistant.reasoning)
        assertEquals(listOf("MCP:list_calendars", "MCP:list_tasks"), firstAssistant.executedActions)
        assertEquals(true, firstAssistant.missingAttributes?.missingGroup)
        assertEquals(true, firstAssistant.missingAttributes?.missingQuadrant)
        assertEquals("写发布说明（明天）", firstAssistant.missingAttributes?.pendingTaskSummary)
        assertEquals("已补充属性 · 分组：工作 / 四象限：重要且紧急", firstAssistant.submittedAttributesSummary)
        assertFalse(firstAssistant.isError)

        val calPromptMsg = decoded.messages[2]
        assertEquals("event", calPromptMsg.missingCalendarAttributes?.target)
        assertEquals(true, calPromptMsg.missingCalendarAttributes?.missingCalendar)
        assertEquals(true, calPromptMsg.missingCalendarAttributes?.missingCalendarType)
        assertEquals("项目评审 · 09:00-10:00", calPromptMsg.missingCalendarAttributes?.pendingSummary)

        val errorMsg = decoded.messages[3]
        assertTrue(errorMsg.isError)
        assertEquals("请求失败：HTTP 429 rate limited", errorMsg.text)

        // Wire context retains null assistant content, tool_calls array, tool response, and final assistant message
        assertEquals(JsonNull, decoded.wireMessages[1]["content"])
        assertEquals("call_001", decoded.wireMessages[2]["tool_call_id"]?.toString()?.trim('"'))
    }

    @Test
    fun localAiChatHistory_atomicFilePersistenceReloadAndClear() {
        val tempDir = Files.createTempDirectory("laplace_ai_chat_test").toFile()
        try {
            val file = File(tempDir, "laplace_local_ai/ai_chat_history.json")

            // Missing file loads cleanly as empty history
            assertEquals(LocalAiChatHistory(), LocalStateStore.readAiChatHistoryFromFile(file))
            assertFalse(file.exists())

            // Persist full history and verify reload
            val rich = sampleRichHistory()
            LocalStateStore.writeAiChatHistoryToFile(file, rich)
            assertTrue(file.exists())
            assertEquals(rich, LocalStateStore.readAiChatHistoryFromFile(file))

            // Verify atomic write left zero stray .tmp files behind
            val siblings = file.parentFile?.listFiles().orEmpty()
            assertEquals(listOf("ai_chat_history.json"), siblings.map { it.name })

            // Overwrite with an appended follow-up turn
            val updated = rich.copy(
                messages = rich.messages + AiChatMsg(id = "msg_u2", role = "user", text = "继续"),
                wireMessages = rich.wireMessages + buildJsonObject {
                    put("role", "user")
                    put("content", "继续")
                }
            )
            LocalStateStore.writeAiChatHistoryToFile(file, updated)
            assertEquals(updated, LocalStateStore.readAiChatHistoryFromFile(file))

            // Clear removes the local file and yields empty history
            assertTrue(LocalStateStore.deleteAiChatHistoryFile(file))
            assertFalse(file.exists())
            val afterClear = LocalStateStore.readAiChatHistoryFromFile(file)
            assertTrue(afterClear.messages.isEmpty())
            assertTrue(afterClear.wireMessages.isEmpty())

            // Writing an empty history also deletes any existing file cleanly
            LocalStateStore.writeAiChatHistoryToFile(file, rich)
            assertTrue(file.exists())
            LocalStateStore.writeAiChatHistoryToFile(file, LocalAiChatHistory())
            assertFalse(file.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun localAiChatHistory_corruptedFileFallsBackToEmptyWithoutCrashing() {
        val tempDir = Files.createTempDirectory("laplace_ai_chat_corrupt").toFile()
        try {
            val file = File(tempDir, "ai_chat_history.json")
            file.writeText("{not valid json!!!", Charsets.UTF_8)
            val loaded = LocalStateStore.readAiChatHistoryFromFile(file)
            assertEquals(LocalAiChatHistory(), loaded)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun serverBootstrapSchema_excludesLocalAiChatHistory() {
        val bootstrapJson = AppJson.encodeToString(BootstrapResponse())
        assertFalse(bootstrapJson.contains("aiChatMessages"))
        assertFalse(bootstrapJson.contains("wireMessages"))
        assertFalse(bootstrapJson.contains("ai_chat_history"))
    }
}
