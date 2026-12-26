package www.xdyl.hygge.com.appearance

/** 纯 Kotlin 的请求仲裁；不依赖 Android，可单独回归测试。 */
internal class UiCascade<T> {
    private data class Entry<T>(val priority: Int, val sequence: Long, val value: T)
    private val entries = linkedMapOf<String, Entry<T>>()
    private var sequence = 0L

    fun put(owner: String, priority: Int, value: T) {
        require(owner.isNotBlank()) { "请求方标识不能为空" }
        require(owner.length <= 120) { "请求方标识过长" }
        entries[owner] = Entry(priority, sequence++, value)
    }

    fun remove(owner: String): Boolean = entries.remove(owner) != null
    fun clear() = entries.clear()
    fun ordered(): List<T> = entries.values
        .sortedWith(compareBy<Entry<T>> { it.priority }.thenBy { it.sequence })
        .map { it.value }
    fun owners(): Set<String> = entries.keys.toSet()
}

/**
 * 单个属性的可撤回所有权。业务代码修改过属性后，撤回不会写回陈旧值。
 * getter/setter 只保存在所属 View 的 tag 中，不放入全局强引用表。
 */
internal class UiOwnedValue<T>(private val read: () -> T, private val write: (T) -> Unit) {
    private var original: T = read()
    private var applied: T = original
    private var owned = false
    private var requested: T? = null

    fun baseline(): T {
        val now = read()
        if (!owned || now != applied) original = now
        return original
    }

    fun apply(value: T) {
        baseline()
        if ((!owned || read() != applied || value != requested) && read() != value) write(value)
        requested = value
        applied = read()
        owned = true
    }

    fun hasExternalChange(): Boolean = owned && read() != applied

    fun restore() {
        if (owned && read() == applied && read() != original) write(original)
        owned = false
    }
}
