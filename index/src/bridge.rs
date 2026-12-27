use super::{Index, MAX_BYTES, MAX_QUERY};
use jni::{
    objects::{JByteArray, JObject},
    sys::{jint, jintArray},
    JNIEnv,
};
use std::sync::{Arc, Mutex};
// Opaque slots, never raw pointers. A running query owns an immutable snapshot.
static SLOTS: Mutex<[Option<Arc<Index>>; 16]> = Mutex::new([const { None }; 16]);
#[no_mangle]
pub extern "system" fn Java_org_smartiscan_search_Native_build(
    env: JNIEnv,
    _obj: JObject,
    input: JByteArray,
    mask: jint,
) -> jint {
    let create = || {
        if env.get_array_length(&input).ok()? as usize > MAX_BYTES || !(0..4096).contains(&mask) {
            return None;
        }
        let idx = Index::build(&env.convert_byte_array(input).ok()?, mask as u16)?;
        let mut slots = SLOTS.lock().ok()?;
        let id = slots.iter().position(Option::is_none)?;
        slots[id] = Some(Arc::new(idx));
        Some(id as jint)
    };
    create().unwrap_or(-1)
}
#[no_mangle]
pub extern "system" fn Java_org_smartiscan_search_Native_release(
    _env: JNIEnv,
    _obj: JObject,
    id: jint,
) {
    if let Ok(mut slots) = SLOTS.lock() {
        if let Some(slot) = slots.get_mut(id as usize) {
            *slot = None;
        }
    }
}
#[no_mangle]
pub extern "system" fn Java_org_smartiscan_search_Native_find(
    env: JNIEnv,
    _obj: JObject,
    id: jint,
    input: JByteArray,
) -> jintArray {
    let run = || {
        if env.get_array_length(&input).ok()? as usize > MAX_QUERY * 4 {
            return None;
        }
        let idx = SLOTS.lock().ok()?.get(id as usize)?.clone()?;
        let data = env.convert_byte_array(input).ok()?;
        let hits = idx.find(std::str::from_utf8(&data).ok()?);
        let result = env.new_int_array(hits.len() as i32).ok()?;
        env.set_int_array_region(&result, 0, &hits).ok()?;
        Some(result.into_raw())
    };
    run().unwrap_or(std::ptr::null_mut())
}
