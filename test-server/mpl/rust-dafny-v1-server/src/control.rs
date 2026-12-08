//! Controls that the commons test runner sends between tests.
//!
//! `POST /control/coverage` exists only in a build with
//! `RUSTFLAGS="-C instrument-coverage --cfg testserver_coverage"`, and
//! `POST /control/mutant` only in the mutation tool's build with
//! `--cfg testserver_mutants`. The mutation tool adds the
//! `test-server-control` crate that the mutant switch needs.

#[cfg(testserver_coverage)]
mod llvm {
    use std::ffi::{c_char, c_int};

    // The LLVM profile runtime that `-C instrument-coverage` links into the binary.
    extern "C" {
        pub fn __llvm_profile_set_filename(name: *const c_char);
        pub fn __llvm_profile_write_file() -> c_int;
        pub fn __llvm_profile_reset_counters();
    }
}

/// Writes the coverage counters to the file named in the body, then sets them all to zero.
///
/// The runner calls this after each test, so each file holds the lines that one test ran.
#[cfg(testserver_coverage)]
pub async fn dump_coverage(path: String) -> (axum::http::StatusCode, String) {
    use axum::http::StatusCode;
    use std::ffi::CString;
    use std::sync::Mutex;

    // Two dumps at once would mix up their file names and resets.
    static LOCK: Mutex<()> = Mutex::new(());
    let _guard = LOCK.lock().unwrap_or_else(|poisoned| poisoned.into_inner());

    let Ok(test_file) = CString::new(path.as_str()) else {
        return (StatusCode::BAD_REQUEST, format!("bad coverage path {path:?}"));
    };
    // At exit the runtime writes to the last file name it was given,
    // so after the dump it gets the server's own LLVM_PROFILE_FILE back.
    let Ok(exit_file) = CString::new(std::env::var("LLVM_PROFILE_FILE").unwrap_or_default()) else {
        return (StatusCode::INTERNAL_SERVER_ERROR, "bad LLVM_PROFILE_FILE".to_owned());
    };
    // SAFETY: both names are NUL-terminated and the runtime copies them.
    let status = unsafe {
        llvm::__llvm_profile_set_filename(test_file.as_ptr());
        let status = llvm::__llvm_profile_write_file();
        llvm::__llvm_profile_reset_counters();
        llvm::__llvm_profile_set_filename(exit_file.as_ptr());
        status
    };
    if status == 0 {
        (StatusCode::OK, String::new())
    } else {
        (
            StatusCode::INTERNAL_SERVER_ERROR,
            format!("the LLVM profile runtime could not write {path}"),
        )
    }
}

/// Turns on the mutant whose id is the body, and every other mutant off. 0 turns them all off.
#[cfg(testserver_mutants)]
pub async fn set_mutant(id: String) -> (axum::http::StatusCode, String) {
    use axum::http::StatusCode;
    match id.trim().parse() {
        Ok(id) => {
            ::test_server_control::mutant::set(id);
            (StatusCode::OK, String::new())
        }
        Err(e) => (StatusCode::BAD_REQUEST, format!("bad mutant id {id:?}: {e}")),
    }
}

/// The words a panic was raised with.
pub fn panic_message(payload: Box<dyn std::any::Any + Send>) -> String {
    match payload.downcast::<String>() {
        Ok(message) => *message,
        Err(payload) => match payload.downcast::<&'static str>() {
            Ok(message) => (*message).to_owned(),
            Err(_) => "a panic with no message".to_owned(),
        },
    }
}
