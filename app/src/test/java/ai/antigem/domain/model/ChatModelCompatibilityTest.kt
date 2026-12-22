package ai.antigem.domain.model

import exa.language_server_pb.AskQuestionEntry
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/** Synthetic pre-move payloads, exercised from outside :chat-models in both builds. */
class ChatModelCompatibilityTest {
    private val json = Json { ignoreUnknownKeys = true }

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @Test fun olderConversationDefaultsAndSerialName() {
        val stored = """{"id":"chat","sessionId":"session","createdAt":12,"updatedAt":34,"summary":null}"""
        val chat = json.decodeFromString<Conversation>(stored)
        assertEquals(Conversation(id = "chat", sessionId = "session", createdAt = 12, updatedAt = 34), chat)
        assertEquals(AgentKind.AGY, chat.agent)
        assertEquals("CASCADE_RUN_STATUS_IDLE", chat.runStatus)
        assertFalse(chat.isCloud)
        assertEquals("ai.antigem.domain.model.Conversation", Conversation.serializer().descriptor.serialName)
        val encoded = json.encodeToString(chat)
        assertFalse("agent" in json.parseToJsonElement(encoded).jsonObject)
        assertEquals(chat, json.decodeFromString<Conversation>(encoded))
    }

    @Test fun agentNamesAndCloudOwnershipSurviveRoundTrip() {
        // Every AgentKind must survive a save/load round trip, including the ones that
        // cannot be selected any more (an old chat can still hold them).
        val names = listOf("AGY", "CLAUDE", "OPENCODE", "CODEX", "DSH", "PI", "LOCAL")
        assertEquals(names, AgentKind.entries.map { it.name })
        for (name in names) {
            val stored = """{"id":"same","sessionId":"s","agent":"$name","createdAt":1,"updatedAt":2}"""
            val chat = json.decodeFromString<Conversation>(stored)
            assertEquals(name, chat.agent.name)
            assertEquals(chat, json.decodeFromString<Conversation>(json.encodeToString(chat)))
        }
        val cloud = json.decodeFromString<Conversation>("""{"cloudProjectId":"project","readOnly":true,"createdAt":1,"updatedAt":2}""")
        assertTrue(cloud.isCloud && cloud.readOnly)
        assertEquals(cloud, json.decodeFromString<Conversation>(json.encodeToString(cloud)))
    }

    @Test fun draftKeepsGeneratedIdsAndInlineAttachment() {
        val fresh = Conversation(agent = AgentKind.CODEX, createdAt = 1, updatedAt = 2)
        assertNotEquals(UUID.fromString(fresh.id), UUID.fromString(fresh.sessionId))
        assertEquals(fresh, json.decodeFromString<Conversation>(json.encodeToString(fresh)))

        // The conversation fields retained for an unsent visit by Android WindowState.
        // Omitted timestamps use the clock and are not part of the saved draft.
        val stored = """
            {"id":"draft","agent":"AGY","sessionId":"s","modelId":"model",
             "workspaceUri":"file:///project","cloudProjectId":"cloud"}
        """
        val draft = json.decodeFromString<Conversation>(stored)
        val restored = json.decodeFromString<Conversation>(json.encodeToString(draft))
        assertEquals("draft", restored.id)
        assertEquals("s", restored.sessionId)
        assertEquals("model", restored.modelId)
        assertEquals("file:///project", restored.workspaceUri)
        assertEquals("cloud", restored.cloudProjectId)
        assertEquals(AgentKind.AGY, restored.agent)
        val image = ChatAttachment(name = "a.png", path = "", localUri = "content://fixture/a",
            isImage = true, mimeType = "image/png", base64 = "YWJj")
        assertEquals(image, json.decodeFromString<ChatAttachment>(json.encodeToString(image)))
    }

    @Test fun diskTailRetainsCheckpointAndToolReferences() {
        val tail = json.parseToJsonElement("""
            {"v":1,"chatId":"chat","cut":true,"messages":[
              {"id":"user-1","conversationId":"chat","role":"USER","content":"check","createdAt":1,
               "checkpointKey":"turn-1","attachments":[{"id":"ref","name":"a","path":"/a","reference":true}]},
              {"id":"reply-1","conversationId":"chat","role":"ASSISTANT","content":"","createdAt":2,
               "toolCalls":[{"id":"call-1","name":"read","toolType":"VIEW_FILE","command":"/a",
                 "status":"SUCCESS","exitCode":null,"stepIndex":4,"trajectoryId":"t",
                 "images":[{"id":"pic","name":"preview","path":"/cache/p","isImage":true}]}]}
            ]}
        """).jsonObject
        val messages = json.decodeFromJsonElement<List<ChatMessage>>(tail.getValue("messages"))
        assertEquals(listOf("user-1", "reply-1"), messages.map { it.id })
        assertEquals("turn-1", messages.first().checkpointKey)
        assertEquals(ChatAttachment("ref", "a", "/a", reference = true), messages.first().attachments.single())
        val tool = messages.last().toolCalls.single()
        val preview = ChatAttachment("pic", "preview", "/cache/p", isImage = true)
        assertEquals(ToolCall("call-1", "read", ToolType.VIEW_FILE, "/a", status = "SUCCESS",
            stepIndex = 4, trajectoryId = "t", images = listOf(preview)), tool)
        assertEquals(messages, json.decodeFromString<List<ChatMessage>>(json.encodeToString(messages)))
        val block = TurnBlock.Tool(4, tool)
        assertSame(tool, block.toolCall)
        assertEquals("tool_4", block.key)
        assertEquals("checkpoint_5", TurnBlock.Checkpoint(5, 1, 4, "summary", false).key)
    }

    @Test fun wireQuestionKeepsOrderAndFallbackIds() {
        val form = ChoiceQuestionnaire.fromProto("Choose", listOf(
            AskQuestionEntry(question = "First"), AskQuestionEntry(question = "Second", is_multi_select = true)
        ))
        assertEquals(listOf("1", "2"), form.questions.map { it.id })
        assertEquals("Second", form.questions.last().prompt)
        assertTrue(form.questions.last().isMultiSelect)
    }
}
