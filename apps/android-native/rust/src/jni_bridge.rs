use crate::{snapshots, wire, Kind};
use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jint, jintArray, jlong, jlongArray};
use jni::JNIEnv;
use std::panic::{catch_unwind, AssertUnwindSafe};

fn input_text(env: &mut JNIEnv<'_>, text: &JString<'_>) -> Result<String, &'static str> {
    env.get_string(text)
        .map(Into::into)
        .map_err(|_| "Native finance text is invalid")
}

fn provided(value: &str) -> Option<&str> {
    (!value.is_empty()).then_some(value)
}

fn with_jni<'local, T>(
    mut env: JNIEnv<'local>,
    failure: T,
    operation: impl FnOnce(&mut JNIEnv<'local>) -> Result<T, &'static str>,
) -> T {
    let error = match catch_unwind(AssertUnwindSafe(|| operation(&mut env))) {
        Ok(Ok(value)) => return value,
        Ok(Err(message)) => message,
        Err(_) => "Native finance operation failed",
    };
    if matches!(env.exception_check(), Ok(false)) {
        let _ = env.throw_new("java/lang/IllegalStateException", error);
    }
    failure
}

#[no_mangle]
pub extern "system" fn Java_com_disnana_manechan_nativeapp_NativeCoreBridge_buildNative(
    env: JNIEnv,
    _class: JClass,
    packet: JByteArray,
) -> jlong {
    with_jni(env, 0, |env| {
        let packet = env
            .convert_byte_array(packet)
            .map_err(|_| "Could not read native finance packet")?;
        snapshots::insert(wire::build(&packet)?)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_disnana_manechan_nativeapp_NativeCoreBridge_releaseNative(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    with_jni(env, (), |_| snapshots::remove(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_disnana_manechan_nativeapp_NativeCoreBridge_cashFlowNative(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    from: JString,
    through: JString,
) -> jlongArray {
    with_jni(env, std::ptr::null_mut(), |env| {
        let from = input_text(env, &from)?;
        let through = input_text(env, &through)?;
        let flow = snapshots::get(handle)?.cash_flow(provided(&from), provided(&through))?;
        let result = env
            .new_long_array(3)
            .map_err(|_| "Could not allocate native cash flow result")?;
        env.set_long_array_region(&result, 0, &[flow.income, flow.expense, flow.net])
            .map_err(|_| "Could not return native cash flow result")?;
        Ok(result.into_raw())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_disnana_manechan_nativeapp_NativeCoreBridge_searchNative(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    query: JString,
    kind: jint,
    from: JString,
    through: JString,
    offset: jint,
    limit: jint,
) -> jintArray {
    with_jni(env, std::ptr::null_mut(), |env| {
        let query = input_text(env, &query)?;
        let from = input_text(env, &from)?;
        let through = input_text(env, &through)?;
        let kind = if kind == 0 {
            None
        } else {
            let kind = u8::try_from(kind).map_err(|_| "Unknown transaction type")?;
            Some(Kind::from_wire(kind)?)
        };
        let offset = usize::try_from(offset).map_err(|_| "Search offset must be nonnegative")?;
        let limit = usize::try_from(limit).map_err(|_| "Search limit must be nonnegative")?;
        let rows = snapshots::get(handle)?.search(
            &query,
            kind,
            provided(&from),
            provided(&through),
            offset,
            limit,
        )?;
        let positions = rows
            .into_iter()
            .map(jint::try_from)
            .collect::<Result<Vec<_>, _>>()
            .map_err(|_| "Native search result position exceeds signed 32-bit range")?;
        let size =
            jint::try_from(positions.len()).map_err(|_| "Native search result is too large")?;
        let result = env
            .new_int_array(size)
            .map_err(|_| "Could not allocate native search result")?;
        env.set_int_array_region(&result, 0, &positions)
            .map_err(|_| "Could not return native search result")?;
        Ok(result.into_raw())
    })
}
