#pragma once
#include <jni.h>
#include <string>
#include <vector>

namespace spw {

inline void throwJava(JNIEnv *env, const char *cls, const std::string &msg) {
    jclass c = env->FindClass(cls);
    if (c) env->ThrowNew(c, msg.c_str());
}

/** Java String → UTF-8 bytes (avoids JNI "modified UTF-8" for characters outside the BMP). */
inline std::string utf8(JNIEnv *env, jstring s) {
    if (!s) return {};
    jclass strCls = env->GetObjectClass(s);
    jmethodID getBytes = env->GetMethodID(strCls, "getBytes", "(Ljava/lang/String;)[B");
    jstring enc = env->NewStringUTF("UTF-8");
    auto bytes = (jbyteArray) env->CallObjectMethod(s, getBytes, enc);
    env->DeleteLocalRef(enc);
    std::string out;
    if (bytes) {
        jsize n = env->GetArrayLength(bytes);
        out.resize((size_t) n);
        env->GetByteArrayRegion(bytes, 0, n, reinterpret_cast<jbyte *>(&out[0]));
        env->DeleteLocalRef(bytes);
    }
    return out;
}

inline jbyteArray bytes(JNIEnv *env, const std::string &s) {
    jbyteArray a = env->NewByteArray((jsize) s.size());
    env->SetByteArrayRegion(a, 0, (jsize) s.size(), reinterpret_cast<const jbyte *>(s.data()));
    return a;
}

inline void putStats(JNIEnv *env, jlongArray out, const std::vector<jlong> &v) {
    if (!out) return;
    jsize n = std::min<jsize>(env->GetArrayLength(out), (jsize) v.size());
    env->SetLongArrayRegion(out, 0, n, v.data());
}

} // namespace spw
