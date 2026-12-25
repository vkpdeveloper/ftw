//! `app_actions`: the jobs an app starts on in one step.

use calm_mcp_dev::apps::PhoneApp;
use serde_json::json;

use crate::text::{Fields, Read, fields, quoted, short, trim};
use crate::turn::{Done, Turn, fail};

/// Most apps asked about at once; the phone takes no more.
const MAX_APPS: usize = 5;

/// An app action as `app_actions` shows it: id(params): label, with ? on optional params and their words in brackets.
fn action_line(action: &Fields) -> String {
    let param = |param: &Fields| {
        let about = param.said("about");
        let about = if about.is_empty() { about } else { format!(" [{}]", short(&about, 120)) };
        format!("{}{}{about}", param.said("name"), if param.is("required") { "" } else { "?" })
    };
    let params: Vec<String> = action.items("params").into_iter().map(param).collect();
    let params = if params.is_empty() { String::new() } else { format!("({})", params.join(", ")) };
    let marks = match (action.said("kind") == "shortcut", action.is("unverified")) {
        (true, true) => " (shortcut, unverified)",
        (true, false) => " (shortcut)",
        (false, true) => " (unverified)",
        (false, false) => "",
    };
    format!("{}{params}: {}{marks}", action.said("id"), short(&action.said("label"), 120))
}

impl Turn<'_> {
    /// Each app's actions as a line, with its params.
    pub async fn app_actions(&self, args: &Fields) -> Done<String> {
        self.need_act("appActions", "app_actions")?;
        let mut asked: Vec<&str> = Vec::new();
        for app in args.text("apps").unwrap_or_default().split(',').map(trim) {
            if !app.is_empty() && !asked.contains(&app) {
                asked.push(app);
            }
        }
        if asked.is_empty() {
            return fail("Say which apps, such as \"maps, whatsapp\".");
        }
        if asked.len() > MAX_APPS {
            return fail(format!("Ask about at most {MAX_APPS} apps at once."));
        }
        let mut apps: Vec<PhoneApp> = Vec::new();
        for query in asked {
            let (app, _) = self.find_app(query, "app_actions").await?;
            if !apps.iter().any(|known| known.pkg == app.pkg) {
                apps.push(app);
            }
        }
        let query = trim(args.text("query").unwrap_or_default());
        let mut params = json!({"pkgs": apps.iter().map(|app| &app.pkg).collect::<Vec<_>>()});
        if !query.is_empty() {
            params["query"] = query.into();
        }
        let reply = self.agent("agent.actions", fields(params)).await?;
        let mut out = Vec::new();
        let (mut home, mut any) = (false, false);
        for entry in reply.items("apps") {
            let pkg = entry.said("pkg");
            let label = apps.iter().find(|app| app.pkg == pkg).map(|app| app.label.clone()).unwrap_or_default();
            let name = [entry.said("app"), label].into_iter().find(|name| !name.is_empty()).unwrap_or_else(|| pkg.clone());
            if entry.is("missing") {
                out.push(format!("{name} ({pkg}) isn't on the phone."));
                continue;
            }
            if entry.flag("allowed") == Some(false) {
                let why = entry.said("why");
                out.push(format!("{name} ({pkg}): {}.", if why.is_empty() { "not for agents" } else { &why }));
                continue;
            }
            home |= entry.text("shortcuts") == Some("home");
            let actions = entry.items("actions");
            if actions.is_empty() {
                let which = if query.is_empty() { String::new() } else { format!(" match {}", quoted(query)) };
                out.push(format!("{name} ({pkg}): no actions{which}."));
                continue;
            }
            any = true;
            out.push(format!("{name} ({pkg}):"));
            out.extend(actions.into_iter().map(|action| format!("- {}", action_line(action))));
        }
        if any {
            out.push("Run one with run_app_action {app, id, params}.".into());
        }
        if home {
            out.push("App shortcuts need CalmOS as the phone's home app; ask the person if you need them.".into());
        }
        Ok(out.join("\n"))
    }
}
