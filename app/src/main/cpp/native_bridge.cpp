#include <jni.h>
#include <algorithm>
#include <chrono>
#include <cstdlib>
#include <cstdint>
#include <deque>
#include <iomanip>
#include <memory>
#include <mutex>
#include <random>
#include <sstream>
#include <string>
#include <vector>

#include "upstream/core/companion.h"

// The upstream PStr allocator uses PSRAM on the embedded panel and malloc in its simulator.
// Android uses the normal native heap.
namespace st {
void *extMalloc(size_t n) { return std::malloc(n); }
void extFree(void *p) { std::free(p); }
}

namespace {
struct NativeSession {
    st::Companion companion;
    std::mutex queueMutex;
    std::deque<std::vector<uint8_t>> outgoing;
    std::mutex stateMutex;
    bool changed = true;

    NativeSession() {
        companion.nowMs = [] {
            return (int64_t)std::chrono::duration_cast<std::chrono::milliseconds>(
                std::chrono::system_clock::now().time_since_epoch()).count();
        };
        companion.clockValid = [] { return true; };
        companion.randomBytes = [](uint8_t *out, size_t count) {
            std::random_device rd;
            for (size_t i = 0; i < count; ++i) out[i] = static_cast<uint8_t>(rd());
        };
        companion.write = [this](const std::vector<uint8_t> &frame) {
            std::lock_guard<std::mutex> lock(queueMutex);
            if (outgoing.size() < 64) outgoing.push_back(frame);
        };
        companion.onChange = [this] {
            std::lock_guard<std::mutex> lock(stateMutex);
            changed = true;
        };
        companion.onResult = [this](bool, const std::string &) {
            std::lock_guard<std::mutex> lock(stateMutex);
            changed = true;
        };
        companion.onMessage = [this](const st::Conv &, const st::RMsg &) {
            std::lock_guard<std::mutex> lock(stateMutex);
            changed = true;
        };
    }
};

NativeSession *session(jlong handle) { return reinterpret_cast<NativeSession *>(handle); }

std::string jsonEscape(const std::string &s) {
    std::ostringstream o;
    for (unsigned char c : s) {
        switch (c) {
            case '"': o << "\\\""; break;
            case '\\': o << "\\\\"; break;
            case '\b': o << "\\b"; break;
            case '\f': o << "\\f"; break;
            case '\n': o << "\\n"; break;
            case '\r': o << "\\r"; break;
            case '\t': o << "\\t"; break;
            default: if (c < 0x20) o << ' '; else o << static_cast<char>(c);
        }
    }
    return o.str();
}

jstring toJString(JNIEnv *env, const std::string &s) {
    std::vector<jchar> utf16;
    utf16.reserve(s.size());
    for (size_t i = 0; i < s.size();) {
        const uint8_t c = static_cast<uint8_t>(s[i]);
        uint32_t cp = 0xFFFD;
        size_t n = 1;
        if (c < 0x80) cp = c;
        else if ((c & 0xE0) == 0xC0 && i + 1 < s.size()) { cp = ((c & 0x1F) << 6) | (static_cast<uint8_t>(s[i + 1]) & 0x3F); n = 2; }
        else if ((c & 0xF0) == 0xE0 && i + 2 < s.size()) { cp = ((c & 0x0F) << 12) | ((static_cast<uint8_t>(s[i + 1]) & 0x3F) << 6) | (static_cast<uint8_t>(s[i + 2]) & 0x3F); n = 3; }
        else if ((c & 0xF8) == 0xF0 && i + 3 < s.size()) { cp = ((c & 0x07) << 18) | ((static_cast<uint8_t>(s[i + 1]) & 0x3F) << 12) | ((static_cast<uint8_t>(s[i + 2]) & 0x3F) << 6) | (static_cast<uint8_t>(s[i + 3]) & 0x3F); n = 4; }
        i += n;
        if (cp <= 0xFFFF) utf16.push_back(static_cast<jchar>(cp));
        else if (cp <= 0x10FFFF) {
            cp -= 0x10000;
            utf16.push_back(static_cast<jchar>(0xD800 + (cp >> 10)));
            utf16.push_back(static_cast<jchar>(0xDC00 + (cp & 0x3FF)));
        } else utf16.push_back(static_cast<jchar>(0xFFFD));
    }
    return env->NewString(utf16.data(), static_cast<jsize>(utf16.size()));
}

std::string fromJString(JNIEnv *env, jstring value) {
    if (!value) return {};
    const jsize n = env->GetStringLength(value);
    const jchar *chars = env->GetStringChars(value, nullptr);
    if (!chars) return {};
    std::string out;
    out.reserve(static_cast<size_t>(n) * 3);
    for (jsize i = 0; i < n; ++i) {
        uint32_t cp = chars[i];
        if (cp >= 0xD800 && cp <= 0xDBFF && i + 1 < n && chars[i + 1] >= 0xDC00 && chars[i + 1] <= 0xDFFF) {
            cp = 0x10000 + ((cp - 0xD800) << 10) + (chars[++i] - 0xDC00);
        }
        if (cp < 0x80) out.push_back(static_cast<char>(cp));
        else if (cp < 0x800) {
            out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else if (cp < 0x10000) {
            out.push_back(static_cast<char>(0xE0 | (cp >> 12)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else {
            out.push_back(static_cast<char>(0xF0 | (cp >> 18)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        }
    }
    env->ReleaseStringChars(value, chars);
    return out;
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_org_meshtop_android_meshcore_NativeMeshCore_nativeCreate(JNIEnv *, jobject) {
    return reinterpret_cast<jlong>(new NativeSession());
}

extern "C" JNIEXPORT void JNICALL
Java_org_meshtop_android_meshcore_NativeMeshCore_nativeDestroy(JNIEnv *, jobject, jlong handle) {
    delete session(handle);
}

extern "C" JNIEXPORT void JNICALL
Java_org_meshtop_android_meshcore_NativeMeshCore_nativeConnected(JNIEnv *env, jobject, jlong handle, jstring deviceName) {
    auto *s = session(handle);
    if (!s) return;
    // Keep the UI loop and protocol client on the same serialized call path.
    if (deviceName) s->companion.devName = fromJString(env, deviceName);
    s->companion.connected();
}

extern "C" JNIEXPORT void JNICALL
Java_org_meshtop_android_meshcore_NativeMeshCore_nativeDisconnected(JNIEnv *, jobject, jlong handle) {
    auto *s = session(handle);
    if (s) s->companion.disconnected();
}

extern "C" JNIEXPORT void JNICALL
Java_org_meshtop_android_meshcore_NativeMeshCore_nativeOnFrame(JNIEnv *env, jobject, jlong handle, jbyteArray bytes) {
    auto *s = session(handle);
    if (!s || !bytes) return;
    const jsize n = env->GetArrayLength(bytes);
    if (n <= 0 || n > 4096) return;
    std::vector<uint8_t> frame(static_cast<size_t>(n));
    env->GetByteArrayRegion(bytes, 0, n, reinterpret_cast<jbyte *>(frame.data()));
    if (!env->ExceptionCheck()) s->companion.frame(frame.data(), frame.size());
}

extern "C" JNIEXPORT void JNICALL
Java_org_meshtop_android_meshcore_NativeMeshCore_nativeTick(JNIEnv *, jobject, jlong handle) {
    auto *s = session(handle);
    if (s) s->companion.tick();
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_org_meshtop_android_meshcore_NativeMeshCore_nativePollOutgoing(JNIEnv *env, jobject, jlong handle) {
    auto *s = session(handle);
    if (!s) return nullptr;
    std::vector<uint8_t> frame;
    {
        std::lock_guard<std::mutex> lock(s->queueMutex);
        if (s->outgoing.empty()) return nullptr;
        frame = std::move(s->outgoing.front());
        s->outgoing.pop_front();
    }
    auto out = env->NewByteArray(static_cast<jsize>(frame.size()));
    if (out && !frame.empty()) env->SetByteArrayRegion(out, 0, static_cast<jsize>(frame.size()), reinterpret_cast<const jbyte *>(frame.data()));
    return out;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_meshtop_android_meshcore_NativeMeshCore_nativeSendText(JNIEnv *env, jobject, jlong handle, jstring convId, jstring message) {
    auto *s = session(handle);
    if (!s || !convId || !message) return JNI_FALSE;
    const std::string id = fromJString(env, convId);
    const std::string txt = fromJString(env, message);
    const bool ok = s->companion.sendText(id, txt);
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_meshtop_android_meshcore_NativeMeshCore_nativeSnapshot(JNIEnv *env, jobject, jlong handle) {
    auto *s = session(handle);
    if (!s) return toJString(env, "{}");
    const auto &c = s->companion;
    std::ostringstream o;
    o << "{\"state\":" << static_cast<int>(c.state)
      << ",\"stateName\":\"" << jsonEscape(st::radioStateName(c.state)) << "\""
      << ",\"status\":\"" << jsonEscape(c.status) << "\""
      << ",\"deviceName\":\"" << jsonEscape(c.devName) << "\""
      << ",\"selfName\":\"" << jsonEscape(c.selfName) << "\""
      << ",\"firmware\":\"" << jsonEscape(c.fwVersion) << "\""
      << ",\"batteryMv\":" << c.battMv << ",\"contacts\":[";
    for (size_t i = 0; i < c.contacts.size(); ++i) {
        const auto &v = c.contacts[i];
        if (i) o << ',';
        o << "{\"key\":\"" << jsonEscape(v.key.str()) << "\",\"name\":\"" << jsonEscape(v.name.str())
          << "\",\"type\":" << static_cast<int>(v.type) << ",\"favorite\":" << (v.fav() ? "true" : "false") << '}';
    }
    o << "],\"channels\":[";
    for (size_t i = 0; i < c.channels.size(); ++i) {
        const auto &v = c.channels[i];
        if (i) o << ',';
        o << "{\"index\":" << v.idx << ",\"name\":\"" << jsonEscape(v.name) << "\",\"kind\":" << static_cast<int>(v.kind) << '}';
    }
    o << "],\"conversations\":[";
    for (size_t i = 0; i < c.convs.size(); ++i) {
        const auto &v = c.convs[i];
        if (i) o << ',';
        o << "{\"id\":\"" << jsonEscape(v.id) << "\",\"title\":\"" << jsonEscape(v.title)
          << "\",\"channel\":" << (v.isChannel ? "true" : "false") << ",\"unread\":" << v.unread
          << ",\"messageCount\":" << v.msgs.size() << '}';
    }
    o << "]}";
    return toJString(env, o.str());
}
