package com.openjarvis.jarvis

import com.openjarvis.jarvis.core.Grammar
import com.openjarvis.jarvis.core.InMemoryMemoryStore
import com.openjarvis.jarvis.core.Kind
import com.openjarvis.jarvis.core.Learning
import com.openjarvis.jarvis.core.Param
import com.openjarvis.jarvis.core.Reply
import com.openjarvis.jarvis.core.Sealer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import javax.crypto.KeyGenerator

class MemoryAndGrammarTest {

    @Test
    fun rememberReplacesTheSameFact() {
        var t = 0L
        val store = InMemoryMemoryStore { ++t }
        Learning.remember(store, "O usuário mora em Recife.")
        Learning.remember(store, "o usuário mora em Recife")
        Learning.remember(store, "A mãe se chama Ana")
        assertEquals(2, store.list().size)
        // The newest wording wins.
        assertEquals(listOf("A mãe se chama Ana", "o usuário mora em Recife"), Learning.forPrompt(store.list()))
        val gone = Learning.forget(store, "onde o usuário mora em Recife")
        assertEquals(1, gone.size)
        assertEquals("A mãe se chama Ana", store.list().single().text)
    }

    @Test
    fun valuesAreEncrypted() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val sealer = Sealer { key }
        val secret = "token-super-secreto da minha mãe"
        val a = sealer.seal(secret)
        val b = sealer.seal(secret)
        assertFalse(a.contains("secreto"))
        assertNotEquals("a fresh IV every time", a, b)
        assertEquals(secret, sealer.open(a))
        // Flip one real byte of the ciphertext (editing the last base64 character
        // can land on padding bits and change nothing).
        val raw = java.util.Base64.getDecoder().decode(a.removePrefix(Sealer.PREFIX))
        for (i in listOf(0, 12, raw.size - 1)) { // IV, body, tag
            val bad = raw.copyOf().also { it[i] = (it[i].toInt() xor 0x01).toByte() }
            val tampered = Sealer.PREFIX + java.util.Base64.getEncoder().encodeToString(bad)
            try {
                sealer.open(tampered)
                fail("tampered data must not open (byte $i)")
            } catch (e: Exception) {
                // GCM tag check failed: good.
            }
        }
        val other = Sealer { KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() }
        try {
            other.open(a)
            fail("another key must not open it")
        } catch (e: Exception) {
            // expected
        }
    }

    @Test
    fun grammarListsOnlyKnownTools() {
        val tools = listOf(
            CountingTool("lanterna", Kind.ACT, params = listOf(Param("ligar", "boolean"))),
            CountingTool("ligar", Kind.ACT, confirm = true, params = listOf(Param("numero", "string", required = true))),
            CountingTool(Grammar.SKILL_TOOL, Kind.READ),
        )
        val g = Grammar.build(tools)
        assertTrue(g.contains("root ::= \"{\" ws \"\\\"resposta\\\"\""))
        assertTrue(g.contains("\"\\\"lanterna\\\"\""))
        assertTrue(g.contains("kv-t0 ::= \"\\\"ligar\\\"\" ws \":\" ws bool"))
        assertTrue(g.contains("skill-args ::="))
        assertTrue(g.contains("\"\\\"carregador_conectado\\\"\""))
        // Every rule that is used is defined.
        val defined = Regex("(?m)^([a-z0-9-]+) ::=").findAll(g).map { it.groupValues[1] }.toSet()
        val used = g.lines().filter { "::=" in it }.flatMap { identifiers(it.substringAfter("::=")) }.toSet()
        assertEquals(emptySet<String>(), used - defined)
    }

    /** Rule names used on the right side, skipping "strings" and [classes]. */
    private fun identifiers(rhs: String): List<String> {
        val out = mutableListOf<String>()
        var i = 0
        while (i < rhs.length) {
            val c = rhs[i]
            when {
                c == '"' || c == '[' -> {
                    val end = if (c == '"') '"' else ']'
                    i++
                    while (i < rhs.length && rhs[i] != end) i += if (rhs[i] == '\\') 2 else 1
                    i++
                }
                c in 'a'..'z' -> {
                    val start = i
                    while (i < rhs.length && (rhs[i] in 'a'..'z' || rhs[i] in '0'..'9' || rhs[i] == '-')) i++
                    out.add(rhs.substring(start, i))
                }
                else -> i++
            }
        }
        return out
    }

    @Test
    fun repliesAreParsed() {
        assertEquals(Reply.Answer("Oi!"), Reply.parse("""{"resposta": "Oi!"}"""))
        val call = Reply.parse("""{"ferramenta": "lanterna", "args": {"ligar": true}}""") as Reply.Call
        assertEquals("lanterna", call.tool)
        assertTrue(call.args.getBoolean("ligar"))
        assertTrue(Reply.parse("""{"resposta": "sem fim""") is Reply.Invalid)
        assertEquals(Reply.Answer("texto livre"), Reply.parse("texto livre"))
    }
}
