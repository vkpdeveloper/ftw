//! `do_steps`: several actions in one call.

use std::sync::Arc;

use calm_mcp_dev::port::ToolFail;
use calm_mcp_dev::tool::{Content, ToolOutput};
use calm_types::protocol::Feature;
use serde_json::{Value, json};

use crate::follow::Before;
use crate::phone::explain;
use crate::plan::{Local, Plan};
use crate::schema::check_args;
use crate::screen::{Screen, parse_screen, render_screen};
use crate::text::{Fields, Read, fields, quoted, short};
use crate::tools::{STEP_TOOLS, fix_args, tool_named};
use crate::turn::{Done, Turn, fail, step_error, too_old};

/// Most steps in one `agent.batch`; a phone without `agentDo` takes fewer, so there they go in several.
const MAX_STEPS: usize = 20;
const OLD_MAX_STEPS: usize = 10;

fn phone_steps(plan: &Plan) -> impl Iterator<Item = &Fields> {
    plan.pre.iter().chain([&plan.params])
}

fn size(plan: &Plan) -> usize {
    plan.pre.len() + 1
}

/// As many whole plans from the front as go in one batch: at least one, and none past a plan with work after it.
fn chunk(plans: &[Plan], limit: usize) -> &[Plan] {
    let mut count = 0;
    for (k, plan) in plans.iter().enumerate() {
        count += size(plan);
        if plan.local.is_some() || (k > 0 && count > limit) {
            return &plans[..k];
        }
        if plan.follow.is_some() {
            return &plans[..=k];
        }
    }
    plans
}

/// What the answer ends with.
enum Ending {
    /// The screen the last batch left.
    Batch { reply: Fields, screen: Option<Screen> },
    /// The screen a check ended on.
    Checked(Arc<Screen>),
    /// These lines.
    Lines(Vec<String>),
    /// Nothing: the last step read the screen itself.
    Nothing,
}

impl Turn<'_> {
    /// Every step checked here as its own tool would check it, then all of them in as few `agent.batch` calls as the
    /// phone's limit allows. The phone runs them in order, with the same checks as one at a time, and stops at the first
    /// that fails.
    pub async fn steps(&self, raw: &[Value]) -> Done<ToolOutput> {
        let mut plans = Vec::with_capacity(raw.len());
        for (k, step) in raw.iter().filter_map(Value::as_object).enumerate() {
            plans.push(Turn { later: k > 0, ..*self }.plan_step(k + 1, step).await?);
        }
        let limit = if self.has(Feature::AgentDo) { MAX_STEPS } else { OLD_MAX_STEPS };
        let mut lines: Vec<String> = Vec::new();
        let mut ending = Ending::Batch { reply: Fields::new(), screen: None };
        let mut failed = false;
        while lines.len() < plans.len() && !failed {
            let k = lines.len();
            if let Some(local) = &plans[k].local {
                match self.run_local(local).await {
                    Ok(line) => lines.push(format!("{}. {line}", k + 1)),
                    Err(error) => {
                        lines.push(format!("{}. Stopped: {}", k + 1, error.message));
                        failed = true;
                    }
                }
                if local.reads() && !failed {
                    ending = Ending::Nothing;
                } else if matches!(ending, Ending::Nothing) {
                    ending = Ending::Batch { reply: Fields::new(), screen: None };
                }
                continue;
            }
            let chunk = chunk(&plans[k..], limit);
            let reply = self.batch(chunk, &plans[k..]).await?;
            let results: Vec<Option<&Fields>> =
                reply.get("steps").and_then(Value::as_array).into_iter().flatten().map(Value::as_object).collect();
            // The screen at the end of this batch: a step with work after it ends its batch, so it is that step's own.
            let shown = parse_screen(reply.get("screen")).map(Arc::new);
            let mut after = None;
            let mut results = &results[..];
            for plan in chunk {
                // A plan's own steps first: the first that failed, else its last, says how it went.
                let (own, rest) = results.split_at(size(plan).min(results.len()));
                results = rest;
                let whole = own.len() == size(plan);
                let error = own.iter().flatten().find(|step| step.text("error").is_some());
                let Some(result) = error.or(own.last().filter(|_| whole).and_then(Option::as_ref)) else {
                    failed = true;
                    break;
                };
                let at = lines.len() + 1;
                if let Some(refused) = step_error(result) {
                    // Enter that a browser's address bar didn't take: what it holds is opened directly, and the steps
                    // after it go on.
                    match self.enter_in_batch(plan, &refused.msg, &reply, at == plans.len()).await {
                        Some(mut opened) => {
                            lines.push(format!("{at}. {}", opened.remove(0)));
                            after = Some(Ending::Lines(opened));
                        }
                        None => {
                            lines.push(format!("{at}. Stopped: {}", explain(&refused)));
                            failed = true;
                        }
                    }
                    break;
                }
                let line = format!("{}.", plan.said.text(result));
                let Some(follow) = plan.follow.as_ref().filter(|_| plan.params.flag("settle") != Some(false)) else {
                    lines.push(format!("{at}. {line}"));
                    continue;
                };
                // The batch's screen is the one the check starts from and may hand back: its numbers are the ones later
                // taps use.
                if let Some(shown) = &shown {
                    self.state().remember(shown, false);
                }
                let landed = shown.as_ref().map(|shown| shown.pkg.clone());
                let before = Before { line: &line, reply: result, shown: shown.clone(), landed, batch: true };
                let checked = self.follow(follow, before).await?;
                lines.push(format!("{at}. {}", checked.line));
                after = Some(Ending::Checked(checked.screen));
            }
            let screen = shown.map(Arc::unwrap_or_clone);
            ending = after.unwrap_or(Ending::Batch { reply, screen });
        }
        if lines.len() < plans.len() {
            let from = lines.len() + 1;
            lines.push(if from == plans.len() {
                format!("Step {from} was not run.")
            } else {
                format!("Steps {from} to {} were not run.", plans.len())
            });
            failed = true;
        }
        match ending {
            Ending::Nothing => {}
            Ending::Lines(after) => lines.extend(after),
            Ending::Checked(screen) => lines.extend([String::new(), render_screen(&screen, false)]),
            Ending::Batch { reply, screen } => {
                let screen = self.refill(screen, true).await?;
                lines.extend(self.screen_after(&reply, screen.as_ref(), true).1);
            }
        }
        Ok(ToolOutput { content: vec![Content::Text(lines.join("\n"))], is_error: failed, ..ToolOutput::default() })
    }

    async fn plan_step(&self, number: usize, step: &Fields) -> Done<Plan> {
        let mut args = step.clone();
        let named = args.shift_remove("tool");
        let Some(tool) = STEP_TOOLS.into_iter().find(|tool| Some(*tool) == named.as_ref().and_then(Value::as_str)) else {
            return fail(format!("Step {number}: \"tool\" should be one of {}.", STEP_TOOLS.join(", ")));
        };
        if args.contains_key("device") {
            return fail(format!("Step {number}: device goes on do_steps itself, not on a step."));
        }
        let schema = &tool_named(tool).expect("every step tool is a tool").schema;
        let args =
            check_args(schema, &fix_args(tool, &args.into())).map_err(|error| ToolFail::new(format!("Step {number} ({tool}): {error}")))?;
        if tool == "open_app" && args.contains_key("background") {
            return fail(format!(
                "Step {number}: start or end a background run with open_app on its own, then do_steps; every step acts where the run is."
            ));
        }
        let mut plan = self.plan(tool, &args).await.map_err(|error| ToolFail::new(format!("Step {number} ({tool}): {}", error.message)))?;
        if args.flag("settle") == Some(false) {
            plan.params.insert("settle".into(), false.into());
        }
        Ok(plan)
    }

    /// A step done here, between the phone's batches.
    async fn run_local(&self, local: &Local) -> Done<String> {
        Ok(match local {
            Local::ReadText => format!("The screen says:\n{}", self.read_text().await?),
            Local::ReadScreen { all } => format!("The screen now:\n{}", render_screen(&*self.read_screen(*all).await?, *all)),
            Local::Status => format!("Phone status:\n{}", self.status().await?),
            Local::Clipboard(text) => {
                self.set_clipboard(text);
                format!("Put {} on the phone’s clipboard.", quoted(&short(text, 60)))
            }
        })
    }

    /// One `agent.batch`. It names every snap the steps `to_come` use, so the phone keeps those reads through batches that
    /// name none (fresh opens).
    async fn batch(&self, plans: &[Plan], to_come: &[Plan]) -> Done<Fields> {
        let mut keep: Vec<&Value> = Vec::new();
        for snap in to_come.iter().flat_map(phone_steps).filter_map(|step| step.get("snap")) {
            if !keep.contains(&snap) {
                keep.push(snap);
            }
        }
        let mut params = json!({"steps": plans.iter().flat_map(phone_steps).collect::<Vec<_>>()});
        if !keep.is_empty() {
            params["keep"] = json!(keep);
        }
        self.agent("agent.batch", fields(params)).await.map_err(|error| {
            if !too_old(&error) {
                return error;
            }
            ToolFail::new(
                "CalmOS on this phone can't run several steps in one call yet. Do them one at a time with the single tools, and ask the person to update CalmOS on the phone.",
            )
        })
    }
}
