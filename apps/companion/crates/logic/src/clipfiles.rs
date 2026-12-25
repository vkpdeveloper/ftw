//! File paths out of what a file manager puts on the clipboard.

use url::Url;

/// macOS: the plist Finder and CalmOS's own Copy write, an array of paths.
pub fn paths_in_plist(plist: &str) -> Vec<String> {
    let strings = plist.split("<string>").skip(1).filter_map(|part| part.split_once('<'));
    strings.filter(|(path, end)| end.starts_with("/string>") && path.starts_with('/')).map(|(path, _)| unescape(path)).collect()
}

fn unescape(text: &str) -> String {
    let named = [("&lt;", "<"), ("&gt;", ">"), ("&quot;", "\""), ("&apos;", "'")];
    // The ampersand last, so "&amp;lt;" stays "&lt;".
    named.iter().fold(text.to_owned(), |text, (from, to)| text.replace(from, to)).replace("&amp;", "&")
}

/// Linux: a file:// address per line; # lines are comments.
pub fn paths_in_uri_list(list: &str) -> Vec<String> {
    list.lines().filter(|line| line.starts_with("file://")).filter_map(path_of).collect()
}

fn path_of(address: &str) -> Option<String> {
    let mut url = Url::parse(address).ok()?;
    // Some file managers name this computer in the address, which `to_file_path` refuses.
    url.set_host(Some("localhost")).ok()?;
    url.to_file_path().ok()?.into_os_string().into_string().ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn finders_list_keeps_names_with_ampersands_and_spaces_whole() {
        let plist = "<plist version=\"1.0\"><array><string>/Users/v/a &amp; b.txt</string><string>/tmp/&lt;x&gt; &amp;lt;</string><string>no</string></array></plist>";
        assert_eq!(paths_in_plist(plist), ["/Users/v/a & b.txt", "/tmp/<x> &lt;"]);
        assert!(paths_in_plist("").is_empty());
    }

    #[cfg(unix)]
    #[test]
    fn a_linux_file_managers_list() {
        let list = "# copied\r\nfile:///home/v/my%20file.txt\r\nhttps://example.com\r\nfile://mybox/b\r\nfile:///bad%ff";
        assert_eq!(paths_in_uri_list(list), ["/home/v/my file.txt", "/b"]);
    }
}
