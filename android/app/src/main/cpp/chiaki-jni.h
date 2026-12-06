// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#ifndef CHIAKI_JNI_H
#define CHIAKI_JNI_H

#include <stdbool.h>

#define JNI_VERSION JNI_VERSION_1_6

#define BASE_PACKAGE "com/gameblabla/chiaki/lib"
#define JNI_FCN(name) Java_com_gameblabla_chiaki_lib_ChiakiNative_##name

#define E (*env)

// Callbacks arrive on native threads but some also fire on the Java thread that
// made the call; only a thread attached here may be detached again.
JNIEnv *attach_thread_jni(bool *attached);
void detach_thread_jni(bool attached);
/**
 * After a call into Kotlin from a native thread: a thrown exception would still be
 * pending at detach and kill the process, so log and clear it.
 */
void clear_jni_exception(JNIEnv *env);
jobject jnistr_from_ascii(JNIEnv *env, const char *str);

extern JavaVM *global_vm;

#endif
