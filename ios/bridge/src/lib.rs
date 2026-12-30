// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

//! The C interface the iOS app uses to talk to the core. It is declared for
//! Swift in ios/AnkiKit/Sources/CAnkiBridge/include/anki_bridge.h; keep the two
//! in step.
//!
//! Every call takes and returns encoded protobuf messages, like the Python
//! bridge in pylib/rsbridge.

use std::panic::catch_unwind;
use std::panic::AssertUnwindSafe;
use std::ptr;
use std::slice;

use anki::backend::init_backend;
use anki::backend::Backend;
use anki_proto::backend::backend_error::Kind;
use anki_proto::backend::BackendError;
use prost::Message;

/// A buffer owned by Rust, to be released with [anki_bytes_free].
#[repr(C)]
pub struct AnkiBytes {
    data: *mut u8,
    len: usize,
    /// If false, the data is an encoded BackendError.
    ok: bool,
}

impl AnkiBytes {
    fn new(data: Vec<u8>, ok: bool) -> Self {
        let data = Box::into_raw(data.into_boxed_slice());
        AnkiBytes {
            len: data.len(),
            data: data as *mut u8,
            ok,
        }
    }
}

fn error_bytes(message: String) -> Vec<u8> {
    BackendError {
        message,
        kind: Kind::InvalidInput as i32,
        ..Default::default()
    }
    .encode_to_vec()
}

/// Runs `func`, turning a panic into an error: unwinding into Swift would
/// abort the app.
fn guarded(func: impl FnOnce() -> Result<Vec<u8>, Vec<u8>>) -> AnkiBytes {
    let result = catch_unwind(AssertUnwindSafe(func)).unwrap_or_else(|panic| {
        let message = panic
            .downcast_ref::<String>()
            .cloned()
            .or_else(|| panic.downcast_ref::<&str>().map(|s| s.to_string()))
            .unwrap_or_default();
        Err(error_bytes(format!("internal error: {message}")))
    });
    match result {
        Ok(bytes) => AnkiBytes::new(bytes, true),
        Err(bytes) => AnkiBytes::new(bytes, false),
    }
}

/// # Safety
/// `data` must point to `len` readable bytes, unless `len` is 0.
unsafe fn input<'a>(data: *const u8, len: usize) -> &'a [u8] {
    if len == 0 {
        &[]
    } else {
        slice::from_raw_parts(data, len)
    }
}

/// Creates a backend from an encoded BackendInit, or returns null if it is
/// invalid.
///
/// # Safety
/// `init` must point to `len` readable bytes.
#[no_mangle]
pub unsafe extern "C" fn anki_backend_open(init: *const u8, len: usize) -> *mut Backend {
    match catch_unwind(|| init_backend(input(init, len))) {
        Ok(Ok(backend)) => Box::into_raw(Box::new(backend)),
        _ => ptr::null_mut(),
    }
}

/// Runs a service method. May be called from several threads at once.
///
/// # Safety
/// `backend` must come from [anki_backend_open], and `data` must point to `len`
/// readable bytes.
#[no_mangle]
pub unsafe extern "C" fn anki_backend_run(
    backend: *const Backend,
    service: u32,
    method: u32,
    data: *const u8,
    len: usize,
) -> AnkiBytes {
    let (backend, data) = (&*backend, input(data, len));
    guarded(|| backend.run_service_method(service, method, data))
}

/// Saves the RWKV state of the open collection next to it. iOS may end the
/// app in the background without the collection being closed, which is when it
/// is saved otherwise.
///
/// # Safety
/// `backend` must come from [anki_backend_open].
#[no_mangle]
pub unsafe extern "C" fn anki_backend_save_rwkv_state(backend: *const Backend) -> AnkiBytes {
    let backend = &*backend;
    guarded(|| {
        backend
            .save_rwkv_state()
            .map(|_| vec![])
            .map_err(|err| error_bytes(err.to_string()))
    })
}

/// # Safety
/// `bytes` must come from this library, and not have been freed before.
#[no_mangle]
pub unsafe extern "C" fn anki_bytes_free(bytes: AnkiBytes) {
    drop(Box::from_raw(ptr::slice_from_raw_parts_mut(
        bytes.data, bytes.len,
    )));
}

/// # Safety
/// `backend` must come from [anki_backend_open], and not be used any more.
#[no_mangle]
pub unsafe extern "C" fn anki_backend_free(backend: *mut Backend) {
    drop(Box::from_raw(backend));
}

#[cfg(test)]
mod test {
    use super::*;

    #[test]
    fn errors_are_returned_rather_than_unwound() {
        unsafe {
            let backend = anki_backend_open(ptr::null(), 0);
            assert!(!backend.is_null());

            // no collection is open
            let out = anki_backend_save_rwkv_state(backend);
            assert!(!out.ok);
            let err = BackendError::decode(input(out.data, out.len)).unwrap();
            assert!(!err.message.is_empty());
            anki_bytes_free(out);

            anki_backend_free(backend);
        }
    }

    #[test]
    fn panics_become_errors() {
        let out = guarded(|| panic!("oh no"));
        assert!(!out.ok);
        unsafe {
            let err = BackendError::decode(input(out.data, out.len)).unwrap();
            assert_eq!(err.message, "internal error: oh no");
            anki_bytes_free(out);
        }
    }
}
