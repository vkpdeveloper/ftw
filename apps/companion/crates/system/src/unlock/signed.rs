//! What the phone signs, the check of its signatures, and the lines pam_calmos and the CalmOSAuth plugin send
//! (native/pam_calmos/calmos_core.c), byte for byte.

use p256::ecdsa::signature::Verifier;
use p256::ecdsa::{DerSignature, VerifyingKey};
use p256::pkcs8::DecodePublicKey;
use serde_json::Value;

use calm_types::Millis;

use crate::from_b64;

const MAX_FIELD: usize = 1024;

/// What the phone signs to unlock: the nonce, this computer's fingerprint and the time asked.
pub(super) fn unlock_payload(nonce: &str, computer: &str, t: Millis) -> String {
    format!("calmos-unlock-v1\n{nonce}\n{computer}\n{t}")
}

pub(super) fn keychain_payload(nonce: &str, computer: &str) -> String {
    format!("calmos-keychain-v1\n{nonce}\n{computer}")
}

fn p256_key(spki: &str) -> Option<VerifyingKey> {
    if spki.len() > 200 {
        return None;
    }
    VerifyingKey::from_public_key_der(&from_b64(spki)?).ok()
}

/// The P-256 public key (base64 SubjectPublicKeyInfo DER) in a phone's answer.
pub(super) fn key_in(value: &Value) -> Option<String> {
    value.as_str().filter(|spki| p256_key(spki).is_some()).map(str::to_owned)
}

/// The ECDSA P-256 SHA-256 signature (DER, base64) in a phone's answer, if it is `spki`'s over `payload`.
pub(super) fn signature_in<'a>(sig: &'a Value, spki: &str, payload: &str) -> Option<&'a str> {
    let sig = sig.as_str().filter(|sig| sig.len() <= 200)?;
    let signature = DerSignature::from_bytes(from_b64(sig)?.as_slice()).ok()?;
    p256_key(spki)?.verify(payload.as_bytes(), &signature).ok()?;
    Some(sig)
}

/// One request over the socket.
#[derive(Clone, Debug, PartialEq, Eq)]
pub(super) struct Ask {
    pub nonce: String,
    pub user: String,
    pub host: String,
    pub what: What,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub(super) enum What {
    Sudo {
        command: String,
    },
    /// One of macOS's own administrator prompts, from the CalmOSAuth plugin.
    Auth {
        /// The authorization right, e.g. system.preferences.sharing.
        right: String,
        /// The path of the app asking.
        client: String,
    },
}

impl Ask {
    /// `CALMOS1 <sudo|auth> <nonce> <user> <host> <command>`, the last three base64 (calmos_request_line). For auth
    /// the command is `<right>\n<client>`. `None` for anything else.
    pub fn parse(line: &str) -> Option<Self> {
        let line = line.strip_suffix('\n').map_or(line, |line| line.strip_suffix('\r').unwrap_or(line));
        let parts: Vec<&str> = line.split(' ').collect();
        let ["CALMOS1", kind, nonce, user, host, command] = parts[..] else { return None };
        if !(16..=64).contains(&from_b64(nonce)?.len()) {
            return None;
        }
        let (user, host, command) = (field(user).filter(|user| !user.is_empty())?, field(host)?, field(command)?);
        let what = match kind {
            "sudo" => What::Sudo { command },
            "auth" => {
                let (right, client) = command.split_once('\n')?;
                let named = !right.is_empty() && right.bytes().all(|b| b.is_ascii_alphanumeric() || b"._-".contains(&b));
                if !named || client.contains('\n') {
                    return None;
                }
                What::Auth { right: right.into(), client: client.into() }
            }
            _ => return None,
        };
        Some(Self { nonce: nonce.into(), user, host, what })
    }

    /// What the phone signs for it.
    pub fn payload(&self) -> String {
        let Self { nonce, user, host, what } = self;
        match what {
            What::Sudo { command } => format!("calmos-sudo-v1\n{nonce}\n{user}\n{host}\n{command}"),
            What::Auth { right, client } => format!("calmos-auth-v1\n{nonce}\n{user}\n{host}\n{right}\n{client}"),
        }
    }
}

fn field(text: &str) -> Option<String> {
    let value = String::from_utf8_lossy(&from_b64(text)?).into_owned();
    (value.encode_utf16().count() <= MAX_FIELD).then_some(value)
}

/// The answer line both read (calmos_parse_reply, calmos_parse_auth_reply): OK and the signature, for the plugin
/// also the password sealed to it, or NO and why.
pub(super) fn reply_line(answer: Result<String, &str>) -> String {
    match answer {
        Ok(signed) => format!("OK {signed}\n"),
        Err(why) => format!("NO {why}\n"),
    }
}

#[cfg(test)]
mod tests {
    use p256::ecdsa::Signature;
    use p256::ecdsa::SigningKey;
    use p256::ecdsa::signature::Signer;
    use serde_json::json;

    use super::*;
    use crate::fakes::{PhoneKey, unhex};
    use crate::{random, to_b64};

    #[test]
    fn a_signature_checks_out_over_the_exact_payload_and_key_only() {
        let (phone, nonce) = (PhoneKey::new(), to_b64(random::<32>()));
        let payload = unlock_payload(&nonce, "0123456789abcdef", 1_765_700_000_000);
        assert_eq!(payload, format!("calmos-unlock-v1\n{nonce}\n0123456789abcdef\n1765700000000"));
        let sig = json!(phone.sign(&payload));
        let checks = |key: &str, payload: &str, sig: &Value| signature_in(sig, key, payload).is_some();
        assert!(checks(&phone.spki(), &payload, &sig));
        assert!(!checks(&phone.spki(), &unlock_payload(&nonce, "fedcba9876543210", 1_765_700_000_000), &sig));
        assert!(!checks(&phone.spki(), &unlock_payload(&nonce, "0123456789abcdef", 1_765_700_000_001), &sig));
        assert!(!checks(&PhoneKey::new().spki(), &payload, &sig));
        assert!(!checks("junk", &payload, &sig));
        for junk in [json!("not a signature"), json!(null), json!(5)] {
            assert!(!checks(&phone.spki(), &payload, &junk));
        }
    }

    /// Android's keystore signs with either half of the curve's order.
    #[test]
    fn a_signature_with_a_high_s_counts() {
        let key = SigningKey::from_slice(&[0x1f; 32]).unwrap();
        let spki = to_b64(p256::pkcs8::EncodePublicKey::to_public_key_der(key.verifying_key()).unwrap());
        let signature: Signature = key.sign(b"payload");
        let (r, s) = signature.split_scalars();
        for signature in [signature, Signature::from_scalars(*r, -*s).unwrap()] {
            assert!(signature_in(&json!(to_b64(signature.to_der().as_bytes())), &spki, "payload").is_some());
        }
    }

    #[test]
    fn only_p256_keys_are_taken() {
        let spki = PhoneKey::new().spki();
        assert_eq!(key_in(&json!(spki)), Some(spki));
        // Another curve, with its own identifier and a point of the right size for it.
        let p384 = to_b64([unhex("3076301006072a8648ce3d020106052b81040022036200"), vec![4; 97]].concat());
        for bad in [json!(p384), json!(42), json!(null), json!("")] {
            assert_eq!(key_in(&bad), None);
        }
    }

    fn line(kind: &str, nonce: &str, [user, host, command]: [&str; 3]) -> String {
        format!("CALMOS1 {kind} {nonce} {} {} {}\n", to_b64(user), to_b64(host), to_b64(command))
    }

    #[test]
    fn a_line_from_pam_calmos_reads_into_what_it_carries() {
        let nonce = to_b64(random::<32>());
        let command = "sudo launchctl kickstart -k system/com.example";
        let good = line("sudo", &nonce, ["vaibhav", "mac-mini", command]);
        let ask = Ask::parse(&good).unwrap();
        assert_eq!(
            ask,
            Ask { nonce: nonce.clone(), user: "vaibhav".into(), host: "mac-mini".into(), what: What::Sudo { command: command.into() } }
        );
        assert_eq!(ask.payload(), format!("calmos-sudo-v1\n{nonce}\nvaibhav\nmac-mini\n{command}"));

        for bad in [
            String::new(),
            good.replace("CALMOS1", "CALMOS2"),
            good.replace(" sudo ", " unlock "),
            good.replace(&nonce, "AAAA"),
            good.replace(' ', "  "),
            line("sudo", &nonce, ["", "h", "c"]),
            line("sudo", &nonce, ["u", "h", &"x".repeat(2000)]),
            format!("CALMOS1 sudo {nonce} not*b64 {} {}", to_b64("h"), to_b64("c")),
        ] {
            assert_eq!(Ask::parse(&bad), None, "{bad}");
        }
    }

    #[test]
    fn a_line_from_the_plugin_reads_into_the_right_and_the_app_asking() {
        let nonce = to_b64(random::<32>());
        let (right, client) = ("system.preferences.sharing", "/System/Applications/System Settings.app");
        let ask = Ask::parse(&line("auth", &nonce, ["vaibhav", "mac-mini", &format!("{right}\n{client}")])).unwrap();
        assert_eq!(ask.what, What::Auth { right: right.into(), client: client.into() });
        assert_eq!(ask.payload(), format!("calmos-auth-v1\n{nonce}\nvaibhav\nmac-mini\n{right}\n{client}"));
        for bad in ["system.preferences", "\n/x", "rm -rf /\n/x", "a.b\n/x\ny"] {
            assert_eq!(Ask::parse(&line("auth", &nonce, ["u", "h", bad])), None, "{bad}");
        }
    }
}
