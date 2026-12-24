package org.meshtop.android.ui

/** Pure layout policy, based on measured window space (not device type). */
internal data class AppWindowLayout(
    val shortWindow: Boolean,
    val rail: Boolean,
    val bottomBar: Boolean,
    val fullHeader: Boolean,
    val compactHeader: Boolean,
    val compactMesh: Boolean
)

internal fun appWindowLayout(
    widthDp: Float,
    heightDp: Float,
    landscape: Boolean,
    imeVisible: Boolean,
    preferCompact: Boolean,
    fontScale: Float
): AppWindowLayout {
    val short = heightDp < 420f
    val rail = !imeVisible && (widthDp >= 600f ||
        (landscape && widthDp >= 360f) || (short && widthDp >= 480f))
    val full = !imeVisible && !short && !preferCompact && fontScale < 1.5f
    // On extremely short/narrow windows STATUS still exposes settings.
    val compact = !imeVisible && !rail && !full && heightDp >= 300f
    return AppWindowLayout(short, rail, !imeVisible && !rail, full, compact,
        landscape || (short && !imeVisible))
}

internal data class ConversationWindowLayout(
    val compact: Boolean,
    val veryCompact: Boolean,
    val showHeader: Boolean,
    val compactActions: Boolean,
    val scrollComposer: Boolean
)

internal fun conversationWindowLayout(
    widthDp: Float, heightDp: Float, imeVisible: Boolean, fontScale: Float
): ConversationWindowLayout {
    val scale = fontScale.coerceAtLeast(1f)
    val compact = heightDp < 300f * scale
    val veryCompact = heightDp < 190f * scale
    // The platform Back action dismisses the keyboard; the chat header returns
    // automatically. Never remove it from a short non-typing window.
    val header = !imeVisible || heightDp >= 172f * scale
    return ConversationWindowLayout(compact, veryCompact, header,
        widthDp < 300f || fontScale >= 1.5f, heightDp < 130f * scale)
}
