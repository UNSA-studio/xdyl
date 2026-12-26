package www.xdyl.hygge.com.appearance

import org.junit.Assert.*
import org.junit.Test

class UiCascadeTest {
    @Test fun priorityOverridesInsertionOrder() {
        val c = UiCascade<String>()
        c.put("high", 50, "high"); c.put("low", -10, "low")
        assertEquals(listOf("low", "high"), c.ordered())
    }
    @Test fun latestWinsAtEqualPriority() {
        val c = UiCascade<String>()
        c.put("a", 1, "a"); c.put("b", 1, "b"); c.put("a", 1, "new")
        assertEquals(listOf("b", "new"), c.ordered())
    }
    @Test fun sameOwnerReplacesRatherThanAppends() {
        val c = UiCascade<String>()
        c.put("song", 1, "old"); c.put("song", 2, "new")
        assertEquals(listOf("new"), c.ordered())
    }
    @Test fun removalOnlyTouchesOwner() {
        val c = UiCascade<Int>()
        c.put("a", 0, 1); c.put("b", 1, 2)
        assertTrue(c.remove("a")); assertFalse(c.remove("a"))
        assertEquals(listOf(2), c.ordered())
    }
    @Test fun clearRestoresEmptyState() {
        val c = UiCascade<Int>(); c.put("a", 0, 1); c.clear()
        assertTrue(c.ordered().isEmpty()); assertTrue(c.owners().isEmpty())
    }
    @Test(expected = IllegalArgumentException::class) fun emptyOwnerRejected() { UiCascade<Int>().put("  ", 0, 0) }
    @Test fun ownedPropertyRestoresOriginal() {
        var value = 3; val p = UiOwnedValue({ value }, { value = it })
        p.apply(7); p.apply(9); p.restore(); assertEquals(3, value)
    }
    @Test fun businessChangeIsNotClobberedOnRemoval() {
        var value = 3; val p = UiOwnedValue({ value }, { value = it })
        p.apply(7); value = 22; p.restore(); assertEquals(22, value)
    }
    @Test fun reappliedThemeRestoresLatestBusinessValue() {
        var value = 3; val p = UiOwnedValue({ value }, { value = it })
        p.apply(7); value = 22; p.apply(7); assertEquals(7, value)
        p.restore(); assertEquals(22, value)
    }
    @Test fun sameValueDoesNotWriteAgain() {
        var value = 3; var writes = 0
        val p = UiOwnedValue({ value }, { value = it; writes++ })
        p.apply(7); repeat(10) { p.apply(7) }; assertEquals(1, writes)
    }
    @Test fun normalizedSetterDoesNotCreateLayoutLoop() {
        var value = 3; var writes = 0
        val p = UiOwnedValue({ value }, { value = it.coerceAtMost(10); writes++ })
        p.apply(100); repeat(10) { p.apply(100) }; assertEquals(1, writes)
        p.restore(); assertEquals(3, value)
    }
    @Test fun baselineRetainsUnmodifiedOriginal() {
        var value = 3; val p = UiOwnedValue({ value }, { value = it })
        p.apply(7); assertEquals(3, p.baseline()); p.restore()
    }
    @Test fun externalMutationIsDetected() {
        var value = 3; val p = UiOwnedValue({ value }, { value = it })
        p.apply(7); assertFalse(p.hasExternalChange()); value = 8; assertTrue(p.hasExternalChange())
    }
    @Test fun nullablePropertyRestoresNull() {
        var value: String? = null; val p = UiOwnedValue({ value }, { value = it })
        p.apply("theme"); p.restore(); assertNull(value)
    }
    @Test fun repeatedRestoreIsHarmless() {
        var value = 3; val p = UiOwnedValue({ value }, { value = it })
        p.apply(7); p.restore(); value = 11; p.restore(); assertEquals(11, value)
    }
    @Test fun partialStyleMergesWithoutDroppingLowerFields() {
        val base = UiStyle(alpha = 0.7f, cornerDp = 12f, colors = mapOf("one" to 1, "two" to 2))
        val top = UiStyle(alpha = 0.5f, colors = mapOf("one" to 9)).over(base)
        assertEquals(0.5f, top.alpha); assertEquals(12f, top.cornerDp)
        assertEquals(mapOf("one" to 9, "two" to 2), top.colors)
    }
    @Test(expected = IllegalArgumentException::class) fun invalidAlphaRejected() { UiStyle(alpha = Float.NaN) }
    @Test(expected = IllegalArgumentException::class) fun negativeTextSizeRejected() { UiStyle(textSizeSp = -1f) }
    @Test(expected = IllegalArgumentException::class) fun invalidLayoutSizeRejected() { UiStyle(widthDp = -3) }
}
