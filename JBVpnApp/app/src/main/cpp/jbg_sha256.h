/* SHA-256 / HMAC-SHA256 — компактная реализация без внешних зависимостей.
 * Нужна внутри нативного guard-модуля: хэши считаются в C, чтобы подмена
 * результатов в Java-слое не давала ничего (см. jbg_guard.c). */
#ifndef JBG_SHA256_H
#define JBG_SHA256_H

#include <stddef.h>
#include <stdint.h>

typedef struct {
    uint32_t h[8];
    uint64_t len;
    uint8_t buf[64];
    size_t buflen;
} jbg_sha256_ctx;

void jbg_sha256_init(jbg_sha256_ctx *c);
void jbg_sha256_update(jbg_sha256_ctx *c, const void *data, size_t n);
void jbg_sha256_final(jbg_sha256_ctx *c, uint8_t out[32]);
void jbg_sha256(const void *data, size_t n, uint8_t out[32]);

void jbg_hmac_sha256(const void *key, size_t keylen,
                     const void *msg, size_t msglen,
                     uint8_t out[32]);

#endif
