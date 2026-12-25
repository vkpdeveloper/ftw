//! Runs a script as root behind the system's own administrator prompt.

use std::time::Duration;

use calm_types::bridge::{OsName, Outcome};

use crate::machine::{Cmd, Machine};

pub(super) fn outcome(ok: bool, message: impl Into<String>) -> Outcome {
    Outcome { ok, message: message.into() }
}

/// Runs `args` with /bin/sh as root: macOS's prompt, or polkit's through pkexec.
pub async fn as_admin(machine: &dyn Machine, os: OsName, args: &[&str], timeout: Duration) -> Outcome {
    let mac = os == OsName::Darwin;
    let argv = if mac {
        let quoted: Vec<String> =
            args.iter().map(|arg| format!("quoted form of \"{}\"", arg.replace('\\', "\\\\").replace('"', "\\\""))).collect();
        let script = format!("do shell script {} with administrator privileges", quoted.join(" & \" \" & "));
        vec!["osascript".into(), "-e".into(), script]
    } else {
        ["pkexec", "/bin/sh"].iter().chain(args).map(|arg| (*arg).to_owned()).collect()
    };
    let done = machine.run(Cmd::new(argv, timeout)).await;
    if done.ok() {
        return outcome(true, "");
    }
    // -128: Cancel in macOS's prompt. 126: polkit's was dismissed; 127: not allowed.
    let refused = if mac { done.stderr.contains("-128") } else { matches!(done.code, Some(126 | 127)) };
    if refused {
        return outcome(false, "Nothing changed");
    }
    let last: String = done.stderr.trim().rsplit('\n').next().unwrap_or_default().chars().take(200).collect();
    outcome(false, if last.is_empty() { "It did not work".into() } else { last })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::fakes::FakeMachine;
    use crate::machine::Done;

    #[tokio::test]
    async fn a_script_runs_behind_the_systems_own_prompt() {
        let machine = FakeMachine::default();
        let run = async |os, code, stderr: &str| {
            for program in ["pkexec", "osascript"] {
                machine.ends(&[program], Done { code, stdout: String::new(), stderr: stderr.into() });
            }
            as_admin(&machine, os, &["/a b/in.sh", r#"x"\y"#], Duration::from_secs(1)).await
        };
        assert_eq!(run(OsName::Linux, Some(0), "").await, outcome(true, ""));
        assert_eq!(run(OsName::Darwin, Some(0), "").await, outcome(true, ""));
        assert_eq!(
            machine.ran(),
            [
                vec!["pkexec", "/bin/sh", "/a b/in.sh", r#"x"\y"#],
                vec![
                    "osascript",
                    "-e",
                    r#"do shell script quoted form of "/a b/in.sh" & " " & quoted form of "x\"\\y" with administrator privileges"#
                ],
            ]
        );
        for (os, code, stderr, message) in [
            (OsName::Linux, Some(126), "Request dismissed", "Nothing changed"),
            (OsName::Linux, Some(127), "Not authorized", "Nothing changed"),
            (OsName::Linux, Some(1), "one\nno such module\n", "no such module"),
            (OsName::Darwin, Some(1), "0:90: execution error: User canceled. (-128)", "Nothing changed"),
            (OsName::Darwin, Some(1), "", "It did not work"),
            (OsName::Darwin, None, "", "It did not work"),
        ] {
            assert_eq!(run(os, code, stderr).await, outcome(false, message));
        }
    }
}
