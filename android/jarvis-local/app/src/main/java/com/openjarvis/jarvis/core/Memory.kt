package com.openjarvis.jarvis.core

/** One thing Jarvis learned about the user. */
data class Memory(val id: Long, val text: String, val created: Long)

/** Stored encrypted on the phone (see store/Db.kt); in memory in the tests. */
interface MemoryStore {
    fun list(): List<Memory>
    fun add(text: String): Memory
    fun update(id: Long, text: String)
    fun delete(id: Long)
    fun clear()
}

class InMemoryMemoryStore(private val clock: () -> Long = System::currentTimeMillis) : MemoryStore {
    private val items = mutableListOf<Memory>()
    private var next = 1L

    @Synchronized override fun list() = items.toList()

    @Synchronized override fun add(text: String): Memory = Memory(next++, text, clock()).also { items.add(it) }

    @Synchronized override fun update(id: Long, text: String) {
        val i = items.indexOfFirst { it.id == id }
        if (i >= 0) items[i] = items[i].copy(text = text)
    }

    @Synchronized override fun delete(id: Long) {
        items.removeAll { it.id == id }
    }

    @Synchronized override fun clear() = items.clear()
}

/** Learning rules shared by the brain and the memory screen. */
object Learning {
    const val MAX_IN_PROMPT = 40
    const val MAX_LENGTH = 200

    /** Saves a fact, replacing an older one that says the same thing. */
    fun remember(store: MemoryStore, fact: String): Memory? {
        val clean = Text.clip(fact.trim().removeSuffix("."), MAX_LENGTH)
        if (clean.length < 3) return null
        val key = Text.bare(clean)
        val same = store.list().firstOrNull {
            val other = Text.bare(it.text)
            other == key || other.contains(key) || key.contains(other)
        }
        if (same != null) {
            store.update(same.id, clean)
            return same.copy(text = clean)
        }
        return store.add(clean)
    }

    /** Forgets facts that match the words given ("esqueça meu endereço"). */
    fun forget(store: MemoryStore, what: String): List<Memory> {
        val wanted = Text.words(what).filter { it.length > 2 }.toSet()
        if (wanted.isEmpty()) return emptyList()
        val gone = store.list().filter { m -> Text.words(m.text).count { it in wanted } >= minOf(2, wanted.size) }
        gone.forEach { store.delete(it.id) }
        return gone
    }

    /** The newest facts go into the model's instructions. */
    fun forPrompt(memories: List<Memory>): List<String> =
        memories.sortedByDescending { it.created }.take(MAX_IN_PROMPT).map { it.text }
}
