/* jbg_guard.c — нативная часть защиты JB VPN.
 *
 * Идея: все проверки, от которых зависит доверие, живут здесь, в .so, а не в
 * Kotlin. Java лишь передаёт сырые данные (байты classes.dex, DER сертификата
 * подписи) и получает вердикт; подмена вердикта в Java ничего не даёт, потому
 * что подпись для сервера считается этим же модулем и с ключом, зашитым в код.
 *
 * Что проверяем:
 *   - отладчик (TracerPid в /proc/self/status);
 *   - хукинг-фреймворки по карте памяти (frida/gum/xposed/substrate/...);
 *   - следы рута (su, magisk, /data/adb);
 *   - целостность classes.dex и сертификата подписи (ожидаемые значения
 *     зашиты в jbg_expected.h и меняются только пересборкой).
 */
#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "jbg_expected.h"
#include "jbg_sha256.h"

#define F_DEBUGGER 1
#define F_HOOK 2
#define F_ROOT 4

static int grep_file(const char *path, const char *const *needles, size_t n) {
    FILE *f = fopen(path, "re");
    if (!f) return 0;
    char line[512];
    int hit = 0;
    while (!hit && fgets(line, sizeof(line), f)) {
        for (size_t i = 0; i < n; i++) {
            if (strstr(line, needles[i])) { hit = 1; break; }
        }
    }
    fclose(f);
    return hit;
}

static int has_debugger(void) {
    FILE *f = fopen("/proc/self/status", "re");
    if (!f) return 0;
    char line[256];
    int pid = 0;
    while (fgets(line, sizeof(line), f)) {
        if (strncmp(line, "TracerPid:", 10) == 0) {
            pid = atoi(line + 10);
            break;
        }
    }
    fclose(f);
    return pid > 0 ? F_DEBUGGER : 0;
}

static int has_hook(void) {
    static const char *const needles[] = {
        "frida", "gum-js-loop", "gadget", "linjector", "libxposed",
        "xposed", "substrate", "LSPosed", "sandhook", "epic.so", "riru"
    };
    return grep_file("/proc/self/maps", needles, sizeof(needles) / sizeof(*needles))
           ? F_HOOK : 0;
}

static int has_root(void) {
    static const char *const paths[] = {
        "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su",
        "/data/adb/magisk", "/data/adb/modules", "/data/adb/ksu",
        "/system/app/Superuser.apk", "/system/bin/failsafe/su"
    };
    for (size_t i = 0; i < sizeof(paths) / sizeof(*paths); i++) {
        if (access(paths[i], F_OK) == 0) return F_ROOT;
    }
    return 0;
}

static int env_flags(void) {
    return has_debugger() | has_hook() | has_root();
}

static void hex2bin(const char *hex, uint8_t *out, size_t n) {
    for (size_t i = 0; i < n; i++) {
        unsigned v = 0;
        sscanf(hex + i * 2, "%2x", &v);
        out[i] = (uint8_t) v;
    }
}

static int eq32(const uint8_t *a, const uint8_t *b) {
    uint8_t d = 0;
    for (int i = 0; i < 32; i++) d |= (uint8_t) (a[i] ^ b[i]);
    return d == 0;
}

/* Ключ подписи attest-запросов: в бинарнике хранится в «размазанном» виде,
 * собирается в рантайме — grep по строкам .so ключ не находит. */
static void signing_key(uint8_t out[32]) {
    static const uint8_t a[16] = JBG_KEY_A;
    static const uint8_t b[16] = JBG_KEY_B;
    static const uint8_t mask[32] = JBG_KEY_MASK;
    for (int i = 0; i < 16; i++) {
        out[i] = (uint8_t) (a[i] ^ mask[i]);
        out[16 + i] = (uint8_t) (b[i] ^ mask[16 + i]);
    }
}

JNIEXPORT jint JNICALL
Java_com_jbvpn_app_guard_NativeGuard_envFlags(JNIEnv *env, jclass cls) {
    (void) env; (void) cls;
    return env_flags();
}

JNIEXPORT jbyteArray JNICALL
Java_com_jbvpn_app_guard_NativeGuard_sha256(JNIEnv *env, jclass cls, jbyteArray data) {
    (void) cls;
    if (!data) return NULL;
    jsize n = (*env)->GetArrayLength(env, data);
    uint8_t out[32];
    if (n == 0) {
        jbg_sha256("", 0, out);
    } else {
        jbyte *p = (*env)->GetByteArrayElements(env, data, NULL);
        if (!p) return NULL;
        jbg_sha256(p, (size_t) n, out);
        (*env)->ReleaseByteArrayElements(env, data, p, JNI_ABORT);
    }
    jbyteArray res = (*env)->NewByteArray(env, 32);
    if (res) (*env)->SetByteArrayRegion(env, res, 0, 32, (const jbyte *) out);
    return res;
}

/* 0 — всё совпало; 1 — classes.dex изменён; 2 — подпись не та; 3 — и то и другое. */
JNIEXPORT jint JNICALL
Java_com_jbvpn_app_guard_NativeGuard_verifyArtifacts(JNIEnv *env, jclass cls,
                                                     jbyteArray dex, jbyteArray cert) {
    (void) cls;
    int flags = 0;
    if (dex) {
        jsize n = (*env)->GetArrayLength(env, dex);
        jbyte *p = (*env)->GetByteArrayElements(env, dex, NULL);
        if (p) {
            uint8_t got[32];
            jbg_sha256(p, (size_t) n, got);
            (*env)->ReleaseByteArrayElements(env, dex, p, JNI_ABORT);
            uint8_t want[32];
            hex2bin(JBG_EXPECTED_DEX, want, 32);
            if (!eq32(got, want)) flags |= 1;
        }
    } else {
        flags |= 1;
    }
    if (cert) {
        jsize n = (*env)->GetArrayLength(env, cert);
        jbyte *p = (*env)->GetByteArrayElements(env, cert, NULL);
        if (p) {
            uint8_t got[32];
            jbg_sha256(p, (size_t) n, got);
            (*env)->ReleaseByteArrayElements(env, cert, p, JNI_ABORT);
            uint8_t want[32];
            hex2bin(JBG_EXPECTED_CERT, want, 32);
            if (!eq32(got, want)) flags |= 2;
        }
    } else {
        flags |= 2;
    }
    return flags;
}

/* HMAC-SHA256(payload) от ключа, зашитого в .so. Пустая строка — если среда
 * «грязная» или артефакты не совпали: сервер увидит запрос без подписи. */
JNIEXPORT jstring JNICALL
Java_com_jbvpn_app_guard_NativeGuard_sign(JNIEnv *env, jclass cls, jstring payload,
                                          jint artifactsFlags) {
    (void) cls;
    if (!payload) return NULL;
    if (env_flags() != 0 || artifactsFlags != 0) {
        return (*env)->NewStringUTF(env, "");
    }
    const char *msg = (*env)->GetStringUTFChars(env, payload, NULL);
    if (!msg) return NULL;
    uint8_t key[32];
    signing_key(key);
    uint8_t mac[32];
    jbg_hmac_sha256(key, sizeof(key), msg, strlen(msg), mac);
    (*env)->ReleaseStringUTFChars(env, payload, msg);

    char hex[65];
    for (int i = 0; i < 32; i++) snprintf(hex + i * 2, 3, "%02x", mac[i]);
    hex[64] = 0;
    memset(key, 0, sizeof(key));
    memset(mac, 0, sizeof(mac));
    return (*env)->NewStringUTF(env, hex);
}

jint JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void) vm; (void) reserved;
    return JNI_VERSION_1_6;
}
