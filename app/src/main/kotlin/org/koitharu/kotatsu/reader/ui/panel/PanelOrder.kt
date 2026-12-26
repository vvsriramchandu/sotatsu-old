// Ported from Marelle (https://github.com/druidikstorm/Marelle), Apache License 2.0.
// Reading order of panels, rewritten in Kotlin for Mihon.
package org.koitharu.kotatsu.reader.ui.panel

import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal object PanelOrder {

    /** Joins the two halves of a panel that crosses the fold of a double page. */
    fun mergeAcrossFold(panels: List<RectF>): List<RectF> {
        val out = panels.toMutableList()
        var i = 0
        while (i < out.size) {
            val a = out[i]
            val b = out.firstOrNull { b ->
                b !== a &&
                    abs(a.right - 0.5f) <= 0.02f &&
                    abs(b.left - 0.5f) <= 0.02f &&
                    min(a.bottom, b.bottom) - max(a.top, b.top) >= 0.8f * max(a.height(), b.height())
            }
            if (b == null) {
                i++
            } else {
                out[i] = RectF(a.left, min(a.top, b.top), b.right, max(a.bottom, b.bottom))
                out.removeAt(out.indexOfFirst { it === b })
                i = 0
            }
        }
        return out
    }

    fun sort(panels: List<RectF>, spread: Boolean, rtl: Boolean): List<RectF> {
        // Inset panels are read before or after the panel they sit on
        val insets = panels.filter { p -> panels.any { q -> q !== p && isInset(p, q) } }
        val hosts = sortHosts(panels.filter { p -> insets.none { it === p } }, spread, rtl)
        if (hosts.isEmpty()) return sortRecursive(panels, rtl)

        val owned = insets.groupBy { inset ->
            val host = hosts.filter { isInset(inset, it) }.minByOrNull { it.width() * it.height() } ?: hosts[0]
            hosts.indexOfFirst { it === host }
        }
        return hosts.flatMapIndexed { index, host ->
            val (before, after) = owned[index].orEmpty().partition {
                val offset = it.centerX() - host.centerX()
                if (rtl) offset > 0 else offset < 0
            }
            sortRecursive(before, rtl) + host + sortRecursive(after, rtl)
        }
    }

    private fun isInset(inner: RectF, outer: RectF): Boolean {
        val area = inner.width() * inner.height()
        val overlap = max(0f, min(inner.right, outer.right) - max(inner.left, outer.left)) *
            max(0f, min(inner.bottom, outer.bottom) - max(inner.top, outer.top))
        return area < outer.width() * outer.height() && overlap >= 0.85f * area
    }

    private fun sortHosts(panels: List<RectF>, spread: Boolean, rtl: Boolean): List<RectF> {
        if (spread && panels.size > 1) {
            val crossing = panels.any { it.left < 0.5f - it.width() * 0.15f && it.right > 0.5f + it.width() * 0.15f }
            if (!crossing) {
                val (left, right) = panels.partition { it.centerX() < 0.5f }
                val first = if (rtl) right else left
                val second = if (rtl) left else right
                return sortRecursive(first, rtl) + sortRecursive(second, rtl)
            }
        }
        return sortRecursive(panels, rtl)
    }

    private fun sortRecursive(items: List<RectF>, rtl: Boolean): List<RectF> {
        if (items.size <= 1) return items
        val rows = split(items, { it.top }, { it.bottom })
        if (rows.size > 1) return rows.flatMap { sortRecursive(it, rtl) }
        val columns = split(items, { it.left }, { it.right })
        if (columns.size > 1) {
            return (if (rtl) columns.asReversed() else columns).flatMap { sortRecursive(it, rtl) }
        }
        val direction = if (rtl) -1 else 1
        return items.sortedWith(compareBy<RectF> { it.centerY() }.thenBy { direction * it.left })
    }

    private fun split(items: List<RectF>, start: (RectF) -> Float, end: (RectF) -> Float): List<List<RectF>> {
        val groups = mutableListOf<List<RectF>>()
        var group = mutableListOf<RectF>()
        var limit = -Float.MAX_VALUE
        for (item in items.sortedBy(start)) {
            val slack = (end(item) - start(item)) * 0.18f
            if (group.isNotEmpty() && start(item) + slack >= limit) {
                groups += group
                group = mutableListOf()
                limit = -Float.MAX_VALUE
            }
            group += item
            limit = max(limit, end(item) - slack)
        }
        if (group.isNotEmpty()) groups += group
        return groups
    }
}
