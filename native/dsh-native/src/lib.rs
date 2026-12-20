//! Rust-owned native entry point for the DSH LSPosed module.
//!
//! This first slice establishes the exact LSPosed C ABI and a load callback.
//! It intentionally does not install target hooks yet; hook registration is
//! added only after the ABI bootstrap is validated on an ARM64 device.

mod event_buffer;\npub use event_buffer::{Event, EventBuffer};\n\nuse core::ffi::{c_char, c_void};
use core::sync::atomic::{AtomicU32, Ordering};
use std::sync::OnceLock;

pub type HookFun = unsafe extern "C" fn(
    func: *mut c_void,
    replace: *mut c_void,
    backup: *mut *mut c_void,
) -> i32;
pub type UnhookFun = unsafe extern "C" fn(func: *mut c_void) -> i32;
pub type NativeOnModuleLoaded = unsafe extern "C" fn(name: *const c_char, handle: *mut c_void);

#[repr(C)]
#[derive(Clone, Copy)]
pub struct NativeApiEntries {
    pub version: u32,
    pub hook_func: Option<HookFun>,
    pub unhook_func: Option<UnhookFun>,
}

#[derive(Clone, Copy)]
struct NativeApi {
    version: u32,
    hook_func: HookFun,
    unhook_func: UnhookFun,
}

static API: OnceLock<NativeApi> = OnceLock::new();
static LOADED_LIBRARY_CALLBACKS: AtomicU32 = AtomicU32::new(0);

/// Invoke LSPosed's native hook primitive after native_init has completed.
pub unsafe fn hook_function(
    func: *mut c_void,
    replace: *mut c_void,
    backup: *mut *mut c_void,
) -> Result<(), i32> {
    let api = API.get().ok_or(-1)?;
    let result = (api.hook_func)(func, replace, backup);
    if result == 0 { Ok(()) } else { Err(result) }
}

/// Remove a hook previously installed through LSPosed's native API.
pub unsafe fn unhook_function(func: *mut c_void) -> Result<(), i32> {
    let api = API.get().ok_or(-1)?;
    let result = (api.unhook_func)(func);
    if result == 0 { Ok(()) } else { Err(result) }
}

unsafe extern "C" fn on_module_loaded(name: *const c_char, handle: *mut c_void) {
    if name.is_null() || handle.is_null() {
        return;
    }
    LOADED_LIBRARY_CALLBACKS.fetch_add(1, Ordering::Relaxed);
}

/// LSPosed looks up this exact exported symbol from META-INF/xposed/native_init.list.
#[no_mangle]
pub unsafe extern "C" fn native_init(
    entries: *const NativeApiEntries,
) -> Option<NativeOnModuleLoaded> {
    let entries = entries.as_ref()?;
    if entries.version == 0 {
        return None;
    }
    let hook_func = entries.hook_func?;
    let unhook_func = entries.unhook_func?;

    let api = NativeApi {
        version: entries.version,
        hook_func,
        unhook_func,
    };
    let _ = API.set(api);
    Some(on_module_loaded)
}

/// Exposes bootstrap state for diagnostics and ABI smoke tests.
#[no_mangle]
pub extern "C" fn dsh_native_api_version() -> u32 {
    API.get().map(|api| api.version).unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn dsh_native_loaded_library_count() -> u32 {
    LOADED_LIBRARY_CALLBACKS.load(Ordering::Relaxed)
}

#[cfg(test)]
mod tests {
    use super::*;

    unsafe extern "C" fn fake_hook(
        _func: *mut c_void,
        _replace: *mut c_void,
        _backup: *mut *mut c_void,
    ) -> i32 {
        0
    }

    unsafe extern "C" fn fake_unhook(_func: *mut c_void) -> i32 {
        0
    }

    #[test]
    fn api_layout_is_c_compatible() {
        assert_eq!(core::mem::offset_of!(NativeApiEntries, version), 0);
        assert_eq!(core::mem::size_of::<NativeApiEntries>(), core::mem::size_of::<usize>() * 3);
    }

    #[test]
    fn rejects_null_entries() {
        let result = unsafe { native_init(core::ptr::null()) };
        assert!(result.is_none());
    }

    #[test]
    fn rejects_missing_function_pointers() {
        let entries = NativeApiEntries {
            version: 1,
            hook_func: None,
            unhook_func: Some(fake_unhook),
        };
        let result = unsafe { native_init(&entries) };
        assert!(result.is_none());
        let _ = fake_hook as HookFun;
    }
}
