package org.meshtop.android.meshcore

/** JNI facade for the upstream MESHtop Companion implementation. */
object NativeMeshCore {
    init { System.loadLibrary("meshtop_companion") }

    external fun nativeCreate(historySalt: String): Long
    external fun nativeDestroy(handle: Long)
    external fun nativeConnected(handle: Long, deviceName: String)
    external fun nativeDisconnected(handle: Long)
    external fun nativeOnFrame(handle: Long, bytes: ByteArray)
    external fun nativeTick(handle: Long)
    external fun nativePollOutgoing(handle: Long): ByteArray?
    external fun nativeConfigure(handle: Long, operation: Int, text: String, first: Int, second: Int, third: Int, fourth: Int): Boolean
    external fun nativeSendAdvert(handle: Long, flood: Boolean): Boolean
    external fun nativeSendText(handle: Long, conversationId: String, message: String): Boolean
    external fun nativeOpenDm(handle: Long, contactKey: String): String
    external fun nativeMarkRead(handle: Long, conversationId: String)
    external fun nativeSetFavorite(handle: Long, contactKey: String, favorite: Boolean)
    external fun nativeRemoveContact(handle: Long, contactKey: String)
    external fun nativeResetPath(handle: Long, contactKey: String)
    external fun nativeShareContact(handle: Long, contactKey: String)
    external fun nativeTraceRoute(handle: Long, contactKey: String): Boolean
    external fun nativeSnapshot(handle: Long): String
    external fun nativeDrainEvents(handle: Long): String
}
