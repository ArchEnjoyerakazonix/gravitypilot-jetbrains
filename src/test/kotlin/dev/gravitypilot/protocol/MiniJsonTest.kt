package dev.gravitypilot.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MiniJsonTest {

    @Test
    fun `encodes user prompt with escapes and unicode`() {
        val raw = "Исправь баг в \"foo.py\"\nline 2\t\\slash"
        val encoded = AgyProtocolParser.encodeUserPrompt(raw)
        val parsed = MiniJson.parseObject(encoded)
        assertEquals("user", parsed["event"])
        @Suppress("UNCHECKED_CAST")
        val msg = parsed["message"] as Map<String, Any?>
        assertEquals(raw, msg["content"])
    }

    @Test
    fun `parses init step_update and result NDJSON events`() {
        val initLine = """{"event":"init","conversation_id":"conv-123","init":{"cwd":"/proj","tools":["read_file","edit_file"],"permission_mode":"request-review","model":"gemini-4"}}"""
        val init = assertIs<AgyStreamEvent.Init>(AgyProtocolParser.parseStreamLine(initLine))
        assertEquals("conv-123", init.conversationId)
        assertEquals("/proj", init.cwd)
        assertEquals(listOf("read_file", "edit_file"), init.tools)
        assertEquals("gemini-4", init.model)

        val stepLine = """{"event":"step_update","step_update":{"conversation_id":"conv-123","step_index":2,"state":"ACTIVE","step_type":"agent_response","text_delta":"Hello ","usage":{"input_tokens":100,"output_tokens":20,"thinking_tokens":5,"cache_read_tokens":50,"total_tokens":120}}}"""
        val step = assertIs<AgyStreamEvent.StepUpdate>(AgyProtocolParser.parseStreamLine(stepLine))
        assertEquals("ACTIVE", step.state)
        assertEquals("Hello ", step.textDelta)
        assertEquals(100L, step.usage?.inputTokens)
        assertEquals(120L, step.usage?.totalTokens)

        val resultLine = """{"event":"result","result":{"conversation_id":"conv-123","status":"SUCCESS","response":"Done!","duration_seconds":1.42,"num_turns":2,"usage":{"total_tokens":350}}}"""
        val res = assertIs<AgyStreamEvent.Result>(AgyProtocolParser.parseStreamLine(resultLine))
        assertEquals("SUCCESS", res.status)
        assertEquals("Done!", res.response)
        assertEquals(2, res.numTurns)
        assertEquals(350L, res.usage?.totalTokens)
    }

    @Test
    fun `parses one-shot json output`() {
        val out = """{"conversation_id":"abc","status":"SUCCESS","response":"feat(ui): add checkpoint bar\n"}"""
        val res = AgyProtocolParser.parseOneShotJson(out)
        assertTrue(res.isSuccess)
        assertEquals("feat(ui): add checkpoint bar", res.getOrNull())
    }

    @Test
    fun `handles unknown events and malformed json`() {
        val unknown = assertIs<AgyStreamEvent.Unknown>(AgyProtocolParser.parseStreamLine("not json"))
        assertNull(unknown.rawEvent)

        assertFailsWith<MiniJson.JsonException> {
            MiniJson.parse("""{"unterminated": [1, 2}""")
        }
    }
}
