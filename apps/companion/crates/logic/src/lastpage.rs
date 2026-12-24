//! The main window opens on the page that was left last time.

use calm_types::bridge::View;

/// Where the last page is kept across restarts.
pub const LAST_PAGE_KEY: &str = "calmos.lastPage";

/// The page to open on: `asked` when the window was opened for one, else the `saved` one when it
/// still names a page, else Home. A page that can't work now falls back to Home in the window.
pub fn start_page(asked: Option<&str>, saved: Option<&str>) -> View {
    [asked, saved].into_iter().flatten().find_map(View::parse).unwrap_or(View::Home)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn opens_on_the_page_asked_for_else_the_last_one_else_home() {
        assert_eq!(start_page(None, Some("calls")), View::Calls);
        assert_eq!(start_page(Some("notifications"), Some("calls")), View::Notifications);
        assert_eq!(start_page(Some("nowhere"), Some("photos")), View::Photos);
        assert_eq!(start_page(None, Some("inbox")), View::Home);
        assert_eq!(start_page(None, None), View::Home);
    }
}
