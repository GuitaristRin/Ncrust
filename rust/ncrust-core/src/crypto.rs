// 网易云请求加密层：eapi（AES-128-ECB + MD5 签名）与 weapi（双层 AES-128-CBC + raw RSA）。
//
// 固定答案来自 `spec/fixtures/crypto/{eapi,weapi}.json`，由独立的 Node 参考实现生成。
// 参 spec/fixtures/crypto/README.md。xeapi（收藏写入）本轮未实现，见 rust/README.md「未做」。

use aes::Aes128;
use aes::cipher::generic_array::GenericArray;
use aes::cipher::{BlockDecrypt, BlockEncrypt, KeyInit};
use md5::{Digest, Md5};
use num_bigint::BigUint;
use num_traits::Num;

/// eapi 固定密钥：`e82ckenh8dichen8`。
pub const EAPI_KEY: &[u8] = b"e82ckenh8dichen8";

/// weapi 第一层固定密钥：`0CoJUm6Qyw8W8jud`。
const WEAPI_PRESET_KEY: &[u8] = b"0CoJUm6Qyw8W8jud";

/// weapi 固定 IV：`0102030405060708`。
const WEAPI_IV: &[u8] = b"0102030405060708";

/// 网易 weapi 的 RSA 模数（与 Android `WeapiCrypto` / Windows 端一致）。
const RSA_MODULUS_HEX: &str = "00e0b509f6259df8642dbc35662901477df22677ec152b5ff68ace615bb7b725152b3ab17a876aea8a5aa76d2e417629ec4ee341f56135fccf695280104e0312ecbda92557c93870114af6c9d05c4f7f0c3685b7a46bee255932575cce10b424d813cfe4875d3e82047b97ddef52741d546b8e289dc6935b3ece0462db0a22b8e7";

fn pkcs7_pad(data: &[u8]) -> Vec<u8> {
    let pad = 16 - data.len() % 16;
    let mut out = Vec::with_capacity(data.len() + pad);
    out.extend_from_slice(data);
    out.extend(std::iter::repeat_n(pad as u8, pad));
    out
}

fn pkcs7_unpad(data: &[u8]) -> Result<Vec<u8>, String> {
    let Some(&last) = data.last() else {
        return Ok(Vec::new());
    };
    let pad = last as usize;
    if pad == 0 || pad > 16 || pad > data.len() {
        return Err("PKCS#7 填充非法".into());
    }
    if !data[data.len() - pad..].iter().all(|b| *b == last) {
        return Err("PKCS#7 填充字节不一致".into());
    }
    Ok(data[..data.len() - pad].to_vec())
}

/// AES-128-ECB + PKCS#7（eapi 两个方向共用）。
pub fn aes_ecb_encrypt(key: &[u8], plain: &[u8]) -> Vec<u8> {
    let cipher = Aes128::new(GenericArray::from_slice(key));
    let padded = pkcs7_pad(plain);
    let mut out = Vec::with_capacity(padded.len());
    for chunk in padded.chunks_exact(16) {
        let mut block = GenericArray::clone_from_slice(chunk);
        cipher.encrypt_block(&mut block);
        out.extend_from_slice(&block);
    }
    out
}

/// AES-128-ECB 解密（eapi 加密响应用）。
pub fn aes_ecb_decrypt(key: &[u8], ciphertext: &[u8]) -> Result<Vec<u8>, String> {
    if ciphertext.is_empty() || !ciphertext.len().is_multiple_of(16) {
        return Err("AES-ECB 密文长度不是 16 的倍数".into());
    }
    let cipher = Aes128::new(GenericArray::from_slice(key));
    let mut out = Vec::with_capacity(ciphertext.len());
    for chunk in ciphertext.chunks_exact(16) {
        let mut block = GenericArray::clone_from_slice(chunk);
        cipher.decrypt_block(&mut block);
        out.extend_from_slice(&block);
    }
    pkcs7_unpad(&out)
}

/// AES-128-CBC + PKCS#7（weapi 两层）。
pub fn aes_cbc_encrypt(key: &[u8], iv: &[u8], plain: &[u8]) -> Vec<u8> {
    let cipher = Aes128::new(GenericArray::from_slice(key));
    let padded = pkcs7_pad(plain);
    let mut prev = [0u8; 16];
    prev.copy_from_slice(iv);
    let mut out = Vec::with_capacity(padded.len());
    for chunk in padded.chunks_exact(16) {
        let mut block = GenericArray::clone_from_slice(chunk);
        for (i, b) in block.iter_mut().enumerate() {
            *b ^= prev[i];
        }
        cipher.encrypt_block(&mut block);
        prev.copy_from_slice(&block);
        out.extend_from_slice(&block);
    }
    out
}

/// 从 URL 或路径里取出 path：`https://host/eapi/x?y` → `/eapi/x`。
/// eapi 的签名与加密体都只用 path（host 不参与）。
pub fn url_path(url_or_path: &str) -> &str {
    let after_scheme = match url_or_path.find("://") {
        Some(i) => {
            let rest = &url_or_path[i + 3..];
            match rest.find('/') {
                Some(j) => &rest[j..],
                None => "/",
            }
        }
        None => url_or_path,
    };
    match after_scheme.find('?') {
        Some(i) => &after_scheme[..i],
        None => after_scheme,
    }
}

/// eapi 加密：`/eapi/` 重写为 `/api/`，签名串 `nobody<path>use<json>md5forencrypt`，
/// 加密体 `<path>-36cd479b6b5-<json>-36cd479b6b5-<digest>`，输出小写 hex。
pub fn eapi_encrypt(url_or_path: &str, payload_json: &str) -> String {
    let path = url_path(url_or_path).replace("/eapi/", "/api/");
    let digest = format!(
        "{:x}",
        Md5::digest(format!("nobody{path}use{payload_json}md5forencrypt").as_bytes())
    );
    let plain = format!("{path}-36cd479b6b5-{payload_json}-36cd479b6b5-{digest}");
    hex::encode(aes_ecb_encrypt(EAPI_KEY, plain.as_bytes()))
}

/// eapi 加密响应（base64）→ 明文。不是加密响应时调用方应直接按 JSON 解析。
pub fn eapi_decrypt_response(base64_body: &str) -> Result<String, String> {
    use base64::Engine as _;
    let raw = base64::engine::general_purpose::STANDARD
        .decode(base64_body.trim())
        .map_err(|e| format!("eapi 响应 base64 解码失败：{e}"))?;
    let plain = aes_ecb_decrypt(EAPI_KEY, &raw)?;
    let text = String::from_utf8(plain).map_err(|e| format!("eapi 响应不是 UTF-8：{e}"))?;
    Ok(text.trim().to_string())
}

/// weapi 的 raw RSA：`reverse(secKey)` 的字节做大端整数，`^ 65537 mod n`，补足 256 位小写 hex。
fn weapi_enc_sec_key(sec_key: &str) -> String {
    let reversed: String = sec_key.chars().rev().collect();
    let m = BigUint::from_bytes_be(reversed.as_bytes());
    let n = BigUint::from_str_radix(RSA_MODULUS_HEX, 16).expect("模数是合法 hex");
    let e = BigUint::from(65537u32);
    let c = m.modpow(&e, &n);
    let hex = c.to_str_radix(16);
    format!("{hex:0>256}")
}

/// weapi 加密：两层 AES-128-CBC（预设密钥 → 随机 secKey），params 为 base64。
///
/// 注意第二层的输入是**第一层的 base64 文本**，不是第一层密文原始字节
/// （参 Android `WeapiCrypto.encryptParams` 的 `aesCbcEncrypt(aesCbcEncrypt(...))`）。
pub fn weapi_encrypt(payload_json: &str, sec_key: &str) -> (String, String) {
    use base64::Engine as _;
    let first = aes_cbc_encrypt(WEAPI_PRESET_KEY, WEAPI_IV, payload_json.as_bytes());
    let first_b64 = base64::engine::general_purpose::STANDARD.encode(first);
    let second = aes_cbc_encrypt(sec_key.as_bytes(), WEAPI_IV, first_b64.as_bytes());
    (
        base64::engine::general_purpose::STANDARD.encode(second),
        weapi_enc_sec_key(sec_key),
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn url_path_strips_host_and_query() {
        assert_eq!(
            url_path("https://interface.music.163.com/eapi/x/y?a=1"),
            "/eapi/x/y"
        );
        assert_eq!(url_path("/eapi/x/y"), "/eapi/x/y");
        assert_eq!(url_path("https://music.163.com"), "/");
    }

    #[test]
    fn eapi_response_roundtrip() {
        let plain = b"{\"code\":200}";
        let encrypted = aes_ecb_encrypt(EAPI_KEY, plain);
        use base64::Engine as _;
        let b64 = base64::engine::general_purpose::STANDARD.encode(encrypted);
        assert_eq!(eapi_decrypt_response(&b64).unwrap(), "{\"code\":200}");
    }
}
