// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

// The C interface to the core; implemented in ios/bridge/src/lib.rs.

#ifndef ANKI_BRIDGE_H
#define ANKI_BRIDGE_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

typedef struct AnkiBackend AnkiBackend;

typedef struct {
    uint8_t *data;
    size_t len;
    // If false, the data is an encoded BackendError.
    bool ok;
} AnkiBytes;

AnkiBackend *anki_backend_open(const uint8_t *init, size_t len);
AnkiBytes anki_backend_run(const AnkiBackend *backend, uint32_t service, uint32_t method,
                           const uint8_t *data, size_t len);
AnkiBytes anki_backend_save_rwkv_state(const AnkiBackend *backend);
void anki_bytes_free(AnkiBytes bytes);
void anki_backend_free(AnkiBackend *backend);

#endif
