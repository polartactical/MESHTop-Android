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
#include <utility>

#include "upstream/core/companion.h"
#include "upstream/core/sha256.h"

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
    std::mutex eventMutex;
    std::deque<std::string> events;
    uint64_t radioSession = 0;
    uint64_t nextMessageAttempt = 0;
    std::string historySalt;
    uint64_t receptionSequence = 0; // per link; distinct from the payload-derived packet ID
    struct HeardPacketRecord { st::HeardPkt packet; int64_t receivedAt = 0; uint64_t radioSession = 0; uint64_t receptionSequence = 0; };
    std::mutex heardMutex;
    std::deque<HeardPacketRecord> heardPackets;
    std::deque<std::pair<std::string, int64_t>> contactRemovals;

    void recordEvent(const std::string &message) {
        std::lock_guard<std::mutex> lock(eventMutex);
        events.push_back(message);
        while (events.size() > 120) events.pop_front();
    }

    explicit NativeSession(std::string salt) : historySalt(std::move(salt)) {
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
        companion.log = [this](const std::string &line) {
            recordEvent(line);
        };
        companion.onResult = [this](bool, const std::string &) {
            std::lock_guard<std::mutex> lock(stateMutex);
            changed = true;
        };
        companion.onMessage = [this](const st::Conv &, const st::RMsg &) {
            std::lock_guard<std::mutex> lock(stateMutex);
            changed = true;
        };
        companion.onContactRemoved = [this](const std::string &key) {
            if (key.empty()) return;
            std::lock_guard<std::mutex> lock(heardMutex);
            const auto at = companion.nowMs();
            contactRemovals.emplace_back(key, at);
            while (contactRemovals.size() > 80) contactRemovals.pop_front();
        };
        companion.onHeard = [this](const st::HeardPkt &packet) {
            std::lock_guard<std::mutex> lock(heardMutex);
            const auto receivedAt = std::chrono::duration_cast<std::chrono::milliseconds>(
                std::chrono::system_clock::now().time_since_epoch()).count();
            st::HeardPkt safePacket = packet;
            safePacket.text.clear();
            heardPackets.push_back({std::move(safePacket), receivedAt, radioSession, ++receptionSequence});
            while (heardPackets.size() > 80) heardPackets.pop_front();
        };
    }
};

NativeSession *session(jlong handle) { return reinterpret_cast<NativeSession *>(handle); }

const char *responseName(uint8_t code) {
    switch (code) {
        case 0: return "RESP_OK"; case 1: return "RESP_ERR";
        case 2: return "RESP_CONTACTS_START"; case 3: return "RESP_CONTACT";
        case 4: return "RESP_END_OF_CONTACTS"; case 5: return "RESP_SELF_INFO";
        case 6: return "RESP_SENT"; case 7: return "RESP_CONTACT_MSG_RECV";
        case 8: return "RESP_CHANNEL_MSG_RECV"; case 9: return "RESP_CURR_TIME";
        case 10: return "RESP_NO_MORE_MESSAGES"; case 12: return "RESP_BATT_AND_STORAGE";
        case 13: return "RESP_DEVICE_INFO"; case 16: return "RESP_CONTACT_MSG_RECV_V3";
        case 17: return "RESP_CHANNEL_MSG_RECV_V3"; case 18: return "RESP_CHANNEL_INFO";
        case 24: return "RESP_STATS"; case 0x80: return "PUSH_ADVERT";
        case 0x81: return "PUSH_PATH_UPDATED"; case 0x82: return "PUSH_SEND_CONFIRMED";
        case 0x83: return "PUSH_MSG_WAITING"; case 0x88: return "PUSH_LOG_RX_DATA";
        case 0x89: return "PUSH_TRACE_DATA"; case 0x8A: return "PUSH_NEW_ADVERT";
        default: return "UNKNOWN";
    }
}

std::string jsonQuote(const std::string &s) {
    std::ostringstream out;
    out << '"';
    auto emitUnicode = [&out](uint16_t value) {
        static const char *hex = "0123456789abcdef";
        out << "\\u" << hex[(value >> 12) & 0x0F] << hex[(value >> 8) & 0x0F]
            << hex[(value >> 4) & 0x0F] << hex[value & 0x0F];
    };
    for (size_t i = 0; i < s.size();) {
        const uint8_t b0 = static_cast<uint8_t>(s[i]);
        uint32_t cp = 0xFFFD;
        size_t count = 1;
        if (b0 < 0x80) cp = b0;
        else if ((b0 & 0xE0) == 0xC0 && i + 1 < s.size()) {
            const uint8_t b1 = static_cast<uint8_t>(s[i + 1]);
            if ((b1 & 0xC0) == 0x80) { cp = ((b0 & 0x1F) << 6) | (b1 & 0x3F); count = 2; }
        } else if ((b0 & 0xF0) == 0xE0 && i + 2 < s.size()) {
            const uint8_t b1 = static_cast<uint8_t>(s[i + 1]), b2 = static_cast<uint8_t>(s[i + 2]);
            if ((b1 & 0xC0) == 0x80 && (b2 & 0xC0) == 0x80) {
                cp = ((b0 & 0x0F) << 12) | ((b1 & 0x3F) << 6) | (b2 & 0x3F); count = 3;
            }
        } else if ((b0 & 0xF8) == 0xF0 && i + 3 < s.size()) {
            const uint8_t b1 = static_cast<uint8_t>(s[i + 1]), b2 = static_cast<uint8_t>(s[i + 2]), b3 = static_cast<uint8_t>(s[i + 3]);
            if ((b1 & 0xC0) == 0x80 && (b2 & 0xC0) == 0x80 && (b3 & 0xC0) == 0x80) {
                cp = ((b0 & 0x07) << 18) | ((b1 & 0x3F) << 12) | ((b2 & 0x3F) << 6) | (b3 & 0x3F); count = 4;
            }
        }
        i += count;
        if (cp == '"' || cp == '\\') out << '\\' << static_cast<char>(cp);
        else if (cp == '\b') out << "\\b";
        else if (cp == '\f') out << "\\f";
        else if (cp == '\n') out << "\\n";
        else if (cp == '\r') out << "\\r";
        else if (cp == '\t') out << "\\t";
        else if (cp < 0x20) emitUnicode(static_cast<uint16_t>(cp));
        else if (cp < 0x80) out << static_cast<char>(cp);
        else if (cp <= 0xFFFF) emitUnicode(static_cast<uint16_t>(cp));
        else if (cp <= 0x10FFFF) {
            cp -= 0x10000;
            emitUnicode(static_cast<uint16_t>(0xD800 + (cp >> 10)));
            emitUnicode(static_cast<uint16_t>(0xDC00 + (cp & 0x3FF)));
        } else emitUnicode(0xFFFD);
    }
    out << '"';
    return out.str();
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
Java_org_meshtop_android_meshcore_NativeMeshCore_nativeCreate(JNIEnv *env, jobject, jstring historySalt) {
    return reinterpret_cast<jlong>(new NativeSession(fromJString(env, historySalt)));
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
    s->recordEvent("SESSION connected; device=" + s->companion.devName);
    {
        std::lock_guard<std::mutex> lock(s->heardMutex);
        ++s->radioSession;
        s->receptionSequence = 0;
    }
    {
        std::lock_guard<std::mutex> lock(s->queueMutex);
        s->outgoing.clear(); // Never send a frame queued by the previous connection.
    }
    // Android keeps verified per-radio history separately. Start a fresh native
    // transcript for each link rather than exposing the previous radio's chats.
    s->companion.convs.clear();
    s->companion.connected();
    s->recordEvent("SESSION startup; state=" + std::string(st::radioStateName(s->companion.state)));
}

extern "C" JNIEXPORT void JNICALL
Java_org_meshtop_android_meshcore_NativeMeshCore_nativeDisconnected(JNIEnv *, jobject, jlong handle) {
    auto *s = session(handle);
    if (s) {
        s->recordEvent("SESSION disconnected");
        s->companion.disconnected();
        std::lock_guard<std::mutex> lock(s->queueMutex);
        s->outgoing.clear();
    }
}

extern "C" JNIEXPORT void JNICALL
Java_org_meshtop_android_meshcore_NativeMeshCore_nativeOnFrame(JNIEnv *env, jobject, jlong handle, jbyteArray bytes) {
    auto *s = session(handle);
    if (!s || !bytes) return;
    const jsize n = env->GetArrayLength(bytes);
    if (n <= 0 || n > 4096) return;
    std::vector<uint8_t> frame(static_cast<size_t>(n));
    env->GetByteArrayRegion(bytes, 0, n, reinterpret_cast<jbyte *>(frame.data()));
    if (!env->ExceptionCheck()) {
        const auto before = s->companion.state;
        std::ostringstream event;
        event << "RX " << responseName(frame[0]) << " (0x" << std::hex << std::uppercase
              << static_cast<unsigned>(frame[0]) << std::dec << ", " << n << " B)";
        s->recordEvent(event.str());
        if (frame[0] == 0x82 && frame.size() >= 5) {
            const uint32_t ack = static_cast<uint32_t>(frame[1]) |
                (static_cast<uint32_t>(frame[2]) << 8) |
                (static_cast<uint32_t>(frame[3]) << 16) |
                (static_cast<uint32_t>(frame[4]) << 24);
            std::ostringstream ackEvent;
            ackEvent << "DELIVERY_ACK received; token=0x" << std::hex << std::uppercase << ack;
            s->recordEvent(ackEvent.str());
        }
        s->companion.frame(frame.data(), frame.size());
        if (s->companion.state != before) {
            s->recordEvent("STATE " + std::string(st::radioStateName(before)) + " -> " +
                           st::radioStateName(s->companion.state) + ": " + s->companion.status);
        }
    }
}

extern "C" JNIEXPORT void JNICALL
Java_org_meshtop_android_meshcore_NativeMeshCore_nativeTick(JNIEnv *, jobject, jlong handle) {
    auto *s = session(handle);
    if (s) {
        const auto before = s->companion.state;
        s->companion.tick();
        if (s->companion.state != before) {
            s->recordEvent("STATE " + std::string(st::radioStateName(before)) + " -> " +
                           st::radioStateName(s->companion.state) + ": " + s->companion.status);
        }
    }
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
    std::ostringstream event;
    event << "TX command=0x" << std::hex << std::uppercase
          << static_cast<unsigned>(frame.empty() ? 0 : frame[0]) << std::dec
          << " (" << frame.size() << " B)";
    s->recordEvent(event.str());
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
    // Reject rather than silently truncate a message at the upstream 150-byte limit.
    if (txt.empty() || txt.size() > 150 || txt.find('\0') != std::string::npos) return JNI_FALSE;
    const bool ok = s->companion.sendText(id, txt);
    if (ok) {
        if (auto *conversation = s->companion.conv(id); conversation && !conversation->msgs.empty()) {
            auto &sent = conversation->msgs.back();
            sent.clientAttemptId = ++s->nextMessageAttempt;
            sent.clientAttemptLink = s->radioSession;
        }
    }
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_meshtop_android_meshcore_NativeMeshCore_nativeSendAdvert(JNIEnv *, jobject, jlong handle, jboolean flood) {
    auto *s = session(handle);
    if (!s || !s->companion.sendAdvert(flood == JNI_TRUE)) return JNI_FALSE;
    s->recordEvent(flood == JNI_TRUE ? "ADVERT queued: flood" : "ADVERT queued: direct");
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_meshtop_android_meshcore_NativeMeshCore_nativeConfigure(JNIEnv *env, jobject, jlong handle,
                                                               jint operation, jstring text, jint first, jint second, jint third, jint fourth) {
    auto *s = session(handle);
    if (!s || !text) return JNI_FALSE;
    const bool queued = s->companion.configure(operation, fromJString(env, text), first, second, third, fourth);
    if (queued) s->recordEvent("RADIO_CONFIG queued operation=" + std::to_string(operation));
    return queued ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_meshtop_android_meshcore_NativeMeshCore_nativeOpenDm(JNIEnv *env, jobject, jlong handle, jstring contactKey) {
    auto *s = session(handle);
    if (!s || !contactKey) return toJString(env, "");
    const std::string key = fromJString(env, contactKey);
    for (auto &contact : s->companion.contacts) {
        if (contact.key.str() == key) {
            st::Conv &conversation = s->companion.openDm(contact);
            return toJString(env, conversation.id);
        }
    }
    return toJString(env, "");
}

extern "C" JNIEXPORT void JNICALL
Java_org_meshtop_android_meshcore_NativeMeshCore_nativeMarkRead(JNIEnv *env, jobject, jlong handle, jstring conversationId) {
    auto *s = session(handle);
    if (!s || !conversationId) return;
    s->companion.markRead(fromJString(env, conversationId));
}

extern "C" JNIEXPORT void JNICALL
Java_org_meshtop_android_meshcore_NativeMeshCore_nativeSetFavorite(JNIEnv *env, jobject, jlong handle, jstring contactKey, jboolean favorite) {
    auto *s = session(handle);
    if (s && contactKey) s->companion.setFavorite(fromJString(env, contactKey), favorite == JNI_TRUE);
}

extern "C" JNIEXPORT void JNICALL
Java_org_meshtop_android_meshcore_NativeMeshCore_nativeRemoveContact(JNIEnv *env, jobject, jlong handle, jstring contactKey) {
    auto *s = session(handle);
    if (s && contactKey) s->companion.removeContact(fromJString(env, contactKey));
}

extern "C" JNIEXPORT void JNICALL
Java_org_meshtop_android_meshcore_NativeMeshCore_nativeResetPath(JNIEnv *env, jobject, jlong handle, jstring contactKey) {
    auto *s = session(handle);
    if (s && contactKey) s->companion.resetPath(fromJString(env, contactKey));
}

extern "C" JNIEXPORT void JNICALL
Java_org_meshtop_android_meshcore_NativeMeshCore_nativeShareContact(JNIEnv *env, jobject, jlong handle, jstring contactKey) {
    auto *s = session(handle);
    if (s && contactKey) s->companion.shareContact(fromJString(env, contactKey));
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_meshtop_android_meshcore_NativeMeshCore_nativeTraceRoute(JNIEnv *env, jobject, jlong handle, jstring contactKey) {
    auto *s = session(handle);
    if (!s || !contactKey) return JNI_FALSE;
    return s->companion.traceRoute(fromJString(env, contactKey)) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_meshtop_android_meshcore_NativeMeshCore_nativeSnapshot(JNIEnv *env, jobject, jlong handle) {
    auto *s = session(handle);
    if (!s) return toJString(env, "{}");
    const auto &c = s->companion;
    std::ostringstream o;
    o << std::setprecision(12) << "{\"state\":" << static_cast<int>(c.state)
      << ",\"stateName\":" << jsonQuote(st::radioStateName(c.state))
      << ",\"status\":" << jsonQuote(c.status)
      << ",\"deviceName\":" << jsonQuote(c.devName)
      << ",\"selfName\":" << jsonQuote(c.selfName)
      << ",\"selfKey\":" << jsonQuote(c.selfInfoValid ? c.selfKey : std::string())
      << ",\"hasSelfLocation\":" << (c.selfInfoValid && c.hasSelfLoc ? "true" : "false")
      << ",\"selfLatitude\":" << (c.selfInfoValid && c.hasSelfLoc ? c.selfLat : 0.0)
      << ",\"selfLongitude\":" << (c.selfInfoValid && c.hasSelfLoc ? c.selfLon : 0.0)
      << ",\"radioSession\":" << s->radioSession
      << ",\"advertState\":" << static_cast<int>(c.advertState)
      << ",\"advertFlood\":" << (c.advertFlood ? "true" : "false")
      << ",\"advertErrorCode\":" << c.advertErrorCode
      << ",\"radioConfig\":{"
      << "\"valid\":" << (c.selfInfoValid ? "true" : "false")
      << ",\"available\":" << (c.configAvailable() ? "true" : "false")
      << ",\"locked\":" << (c.configLocked ? "true" : "false")
      << ",\"state\":" << static_cast<int>(c.configState)
      << ",\"operation\":" << c.configOperation
      << ",\"errorCode\":" << c.configErrorCode
      << ",\"clockSampleValid\":" << (c.clockSampleValid ? "true" : "false")
      << ",\"clockRadioSeconds\":" << c.clockRadioSeconds
      << ",\"clockPhoneSeconds\":" << c.clockPhoneSeconds
      << ",\"model\":" << jsonQuote(c.model)
      << ",\"firmwareCode\":" << c.fwCode
      << ",\"frequencyMHz\":" << c.freqMHz
      << ",\"bandwidthKHz\":" << c.bwKHz
      << ",\"spreadingFactor\":" << c.sf
      << ",\"codingRate\":" << c.cr
      << ",\"txPower\":" << c.txPower
      << ",\"maxTxPower\":" << c.maxTxPower
      << ",\"clientRepeatMode\":" << c.clientRepeatMode
      << ",\"multiAcks\":" << static_cast<int>(c.multiAcks)
      << ",\"locationPolicy\":" << static_cast<int>(c.locPolicy)
      << ",\"manualAdd\":" << static_cast<int>(c.manualAdd)
      << ",\"pathHashMode\":" << c.pathHashMode
      << ",\"maxChannels\":" << c.maxChannels
      << ",\"channelsReady\":" << (c.configChannelsReady() ? "true" : "false")
      << "}"
      << ",\"firmware\":" << jsonQuote(c.fwVersion)
      << ",\"batteryMv\":" << c.battMv << ",\"contacts\":[";
    for (size_t i = 0; i < c.contacts.size(); ++i) {
        const auto &v = c.contacts[i];
        if (i) o.put(',');
        o << "{\"key\":" << jsonQuote(v.key.str())
          << ",\"name\":" << jsonQuote(v.name.str())
          << ",\"type\":" << static_cast<int>(v.type)
          << ",\"favorite\":" << (v.fav() ? "true" : "false")
          << ",\"pathLen\":" << v.pathLen
          << ",\"lastAdvert\":" << v.lastAdvert
          << ",\"hasLocation\":" << (v.hasLoc ? "true" : "false")
          << ",\"lat\":" << v.lat << ",\"lon\":" << v.lon << '}';
    }
    o << "],\"channels\":[";
    for (size_t i = 0; i < c.channels.size(); ++i) {
        const auto &v = c.channels[i];
        if (i) o.put(',');
        // A locally salted, opaque channel configuration token. Never expose
        // the channel secret or the private app salt to Kotlin or diagnostics.
        std::string input = s->historySalt;
        input.append(reinterpret_cast<const char *>(v.secret), sizeof(v.secret));
        uint8_t digest[32];
        st::sha256(reinterpret_cast<const uint8_t *>(input.data()), input.size(), digest);
        std::ostringstream token;
        token << std::hex << std::setfill('0');
        for (uint8_t byte : digest) token << std::setw(2) << static_cast<unsigned>(byte);
        o << "{\"index\":" << v.idx << ",\"name\":" << jsonQuote(v.name)
          << ",\"kind\":" << static_cast<int>(v.kind)
          << ",\"historyToken\":" << jsonQuote(s->historySalt.empty() ? "" : token.str()) << '}';
    }
    o << "],\"conversations\":[";
    for (size_t i = 0; i < c.convs.size(); ++i) {
        const auto &v = c.convs[i];
        if (i) o.put(',');
        o << "{\"id\":" << jsonQuote(v.id) << ",\"title\":" << jsonQuote(v.title)
          << ",\"peerKey\":" << jsonQuote(v.key)
          << ",\"channel\":" << (v.isChannel ? "true" : "false") << ",\"unread\":" << v.unread
          << ",\"messageCount\":" << v.msgs.size() << ",\"messages\":[";
        for (size_t j = 0; j < v.msgs.size(); ++j) {
            const auto &m = v.msgs[j];
            if (j) o.put(',');
            o << "{\"who\":" << jsonQuote(m.who)
              << ",\"text\":" << jsonQuote(m.text)
              << ",\"timestamp\":" << m.ts
              << ",\"mine\":" << (m.mine ? "true" : "false")
              << ",\"status\":" << static_cast<int>(m.status)
              << ",\"hops\":" << m.hops
              << ",\"heardByCount\":" << m.heard.size()
              << ",\"attemptId\":" << m.clientAttemptId
              << ",\"attemptLink\":" << m.clientAttemptLink
              << ",\"sentTimestamp\":" << m.sentTs
              << ",\"nativeSequence\":" << m.clientMessageSequence
              << ",\"senderIdentity\":" << jsonQuote(m.clientSenderIdentity) << '}';
        }
        o << "]}";
    }
    o << "],\"heardPackets\":[";
    {
        std::lock_guard<std::mutex> lock(s->heardMutex);
        bool firstPacket = true;
        for (const auto &record : s->heardPackets) {
            const auto &packet = record.packet;
            if (!firstPacket) o.put(',');
            firstPacket = false;
            o << "{\"receivedAt\":" << record.receivedAt
              << ",\"radioSession\":" << record.radioSession
              << ",\"receptionSequence\":" << record.receptionSequence
              << ",\"type\":" << static_cast<unsigned>(packet.type)
              << ",\"flood\":" << (packet.flood ? "true" : "false")
              << ",\"hops\":[";
            for (size_t h = 0; h < packet.hops.size(); ++h) {
                if (h) o.put(',');
                o << jsonQuote(packet.hops[h]);
            }
            o << "],\"snr\":" << packet.snr
              << ",\"rssi\":" << packet.rssi
              << ",\"id\":" << packet.id
              << ",\"key\":" << jsonQuote(packet.key)
              << ",\"name\":" << jsonQuote(packet.name)
              << ",\"role\":" << static_cast<unsigned>(packet.role)
              << ",\"hasLocation\":" << (packet.hasLoc ? "true" : "false")
              << ",\"lat\":" << packet.lat
              << ",\"lon\":" << packet.lon
              << ",\"channel\":" << jsonQuote(packet.channel)
              << ",\"sender\":" << jsonQuote(packet.sender)
              << ",\"srcHash\":" << packet.srcHash << '}';
        }
    }
    o << "],\"contactRemovals\":[";
    {
        std::lock_guard<std::mutex> lock(s->heardMutex);
        bool first = true;
        for (const auto &removal : s->contactRemovals) {
            if (!first) o.put(',');
            first = false;
            o << "{\"key\":" << jsonQuote(removal.first) << ",\"at\":" << removal.second << '}';
        }
    }
    o << "]}";
    return toJString(env, o.str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_meshtop_android_meshcore_NativeMeshCore_nativeDrainEvents(JNIEnv *env, jobject, jlong handle) {
    auto *s = session(handle);
    if (!s) return toJString(env, "");
    std::ostringstream out;
    {
        std::lock_guard<std::mutex> lock(s->eventMutex);
        while (!s->events.empty()) {
            out << s->events.front() << '\n';
            s->events.pop_front();
        }
    }
    return toJString(env, out.str());
}
