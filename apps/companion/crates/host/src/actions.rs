//! Every action a window can ask for, and what answers it.

use std::path::PathBuf;
use std::sync::Arc;
use std::task::{Context, Waker};

use calm_link::discovery::Refresh;
use calm_logic::buildshares::can_text_back;
use calm_logic::outbox::never_sent;
use calm_logic_bar::run::{allowed, run_bar_action};
use calm_logic_host::sendto::is_web_link;
use calm_logic_host::usage::UsageSource;
use calm_logic_mirror::prefs::PrefChange;
use calm_logic_mirror::summary::MirrorChange;
use calm_mcp_dev::install;
use calm_types::action::{Action, Answer, Reply, Sent};
use calm_types::bar::{BarOutcome, MemoryChange};
use calm_types::bridge::{HeldSend, OpenWhere, OsName, UsageFeature, View};
use calm_types::protocol::TouchPhase;
use calm_types::requests::Request;
use calm_types::{PushEvent, WindowKind};
use serde_json::{Value, json};
use zeroize::Zeroizing;

use crate::adapters::DeviceLink;
use crate::agents::failed;
use crate::barhost::BarRunner;
use crate::drops::not_dropped;
use crate::engine::{Engine, Here, lock, now};
use crate::outbox::{not_connected, request_of};
use crate::phonefiles::local_files;
use crate::requests::source_of;

const LOCAL_NETWORK_SETTINGS: &str = "x-apple.systempreferences:com.apple.preference.security?Privacy_LocalNetwork";
const MAX_ROW_ID: usize = 400;
const MAX_PREFIX: usize = 64;

/// An answer in the shape its asker expects.
fn typed<T: serde::de::DeserializeOwned>(answer: Answer<Value>) -> Answer<T> {
    let failed = |_| calm_types::bridge::Refused { code: "failed".into(), msg: "Something went wrong".into() };
    serde_json::from_value(answer?).map_err(failed)
}

impl Engine {
    /// Answers once `work` is done.
    fn answer<T: Send + 'static>(&self, reply: Reply<T>, work: impl Future<Output = T> + Send + 'static) {
        self.spawn(async move { reply.send(work.await) });
    }

    #[allow(clippy::too_many_lines, reason = "one line for each thing a window can ask")]
    pub fn act(self: &Here, from: WindowKind, action: Action) {
        let engine = self.clone();
        let parts = self.parts();
        let source = source_of(from);
        let (main, mirror) = (from == WindowKind::Main, from == WindowKind::Mirror);
        match action {
            Action::Request { t, params, tag, reply } => {
                let mut work = Box::pin(async move { reply.send(engine.request_for(from, t, params, tag).await) });
                // It starts here, not on a task's turn: a touch must reach the phone before the moves after it.
                if work.as_mut().poll(&mut Context::from_waker(Waker::noop())).is_pending() {
                    self.spawn(work);
                }
            }
            Action::Dial { number, name, reply } => self.answer(reply, async move {
                let phone = engine.focused();
                engine.request_for(from, "call.dial", json!({ "number": number }), None).await?;
                if let Some(phone) = phone {
                    engine.remember_call(&phone.id, &number, name.as_deref());
                }
                Ok(())
            }),
            Action::NotifDismiss { key } => self.dismiss(&key),
            Action::ClipSet { text } => self.tell_phone("clip.set", json!({ "text": text })),
            Action::LinkOpen { url } => self.tell_phone("link.open", json!({ "url": url })),

            Action::Pair { candidate, reply } => self.answer(reply, self.clone().pair_with(candidate, None)),
            Action::PairCancel => self.pair_cancel(),
            Action::QrStart { reply } => reply.send(parts.start_qr()),
            Action::QrStop => parts.stop_qr(),
            Action::QrConfirm => self.pair_confirm(),
            Action::Unpair { phone_id } => self.remove_phone(&phone_id),
            Action::TryNow => {
                for phone in self.paired() {
                    phone.link.kick();
                }
                self.changed();
            }
            Action::RelaySignIn => {
                if let Some(auth) = &parts.relay_auth {
                    auth.sign_in();
                }
            }
            Action::RelayCancel => {
                if let Some(auth) = &parts.relay_auth {
                    auth.cancel();
                }
            }
            Action::RelaySignOut => {
                if let Some(auth) = &parts.relay_auth {
                    auth.sign_out();
                }
            }
            Action::RefreshCandidates => self.spawn(async move {
                engine.look_for_phones(Refresh::Pairing).await;
                engine.changed();
            }),

            Action::SetSettings { patch } => self.set_settings(&patch),
            Action::SetShortcut { id, accelerator, reply } => {
                self.answer(reply, async move { engine.set_shortcut(id, &accelerator, source).await });
            }
            Action::ResetShortcut { id, reply } => self.answer(reply, async move { engine.reset_shortcut(id).await }),
            Action::ShortcutRecording { on } => self.spawn(async move {
                engine.parts().shortcuts.pause(on).await;
                engine.changed();
            }),
            Action::SetBarShortcut { id, accelerator, row, reply } => {
                self.answer(reply, async move { engine.set_bar_shortcut(&id, &accelerator, row, source).await });
            }
            Action::ChooseSaveFolder { reply } if main => self.answer(reply, async move { engine.choose_save_folder().await }),
            Action::ChooseSaveFolder { reply } => reply.send(false),
            Action::ResetSaveFolder => {
                if main {
                    self.reset_save_folder();
                }
            }
            Action::ShowSaveFolder => {
                if main {
                    self.show_folder(parts.save_folder.make().path.into());
                }
            }

            Action::ReplySend { send, reply } => self.answer(reply, async move { engine.reply_send(from, send).await }),
            Action::HeldDrop { id, reply } => {
                let dropped = lock(&self.outbox).cancel(&id);
                if dropped {
                    self.changed();
                }
                reply.send(dropped);
            }
            Action::SendFiles { paths } => self.spawn(async move { engine.send_files(paths, source).await }),
            Action::SendText { text, reply } => {
                self.used(UsageFeature::SendText, source);
                let peer = self.focused_peer().map(|(_, peer)| peer);
                reply.send(self.send_text_to(peer.as_ref(), &text));
            }
            Action::OpenDownload { path } => self.shell.reveal(path),
            Action::RetryTransfer { id } => {
                self.used(UsageFeature::SendFiles, source);
                if let Some((_, peer)) = self.focused_peer() {
                    self.spawn(async move {
                        // A file that is gone keeps its Try again row.
                        let _ = engine.parts().transfers.retry(&peer, &id).await;
                    });
                }
            }
            Action::ChatSend { chat_id, text, paths, tag, reply } => {
                self.answer(reply, async move { typed(engine.send_chat(from, chat_id, text, paths, Some(tag)).await) });
            }
            Action::ChatOpenFile { attachment_id, name, reply } => {
                self.answer(reply, async move { engine.open_chat_file(from, &attachment_id, &name).await });
            }
            Action::MmsSend { addresses, body, paths, reply } => {
                let body = Some(body).filter(|body| !body.is_empty());
                self.answer(reply, async move { engine.send_mms(from, addresses, body, paths).await.map(drop) });
            }
            Action::SmsOpenPart { part_id, name, reply } => {
                self.answer(reply, async move { engine.open_text_part(from, &part_id, Some(&name)).await });
            }

            Action::ItemPrefetch { item, reply } => self.answer(reply, async move { engine.prefetch_item(&item).await }),
            // Not on tasks: these run in the order they were sent, so a file that was dragged is never deleted.
            Action::ItemsKeep { items } => items.iter().for_each(|item| self.items.cache.keep(item)),
            Action::ItemsForget { paths } => self.items.cache.forget(paths),
            Action::ItemsLocal { items, reply } => self.answer(reply, async move { engine.local_items(items).await }),
            Action::ItemSave { item, replace, reply } => self.answer(reply, async move { engine.save_item(&item, replace).await }),
            Action::ItemCopyImage { item, reply } => self.answer(reply, async move { engine.copy_item_image(&item).await }),
            Action::ItemOpen { item, reply } => self.answer(reply, async move { engine.open_item(&item).await }),
            Action::ItemApps { item, reply } => self.answer(reply, async move { engine.item_apps(&item).await }),
            Action::ItemOpenWith { item, app_id, reply } => {
                self.answer(reply, async move { engine.open_item_with(from, &item, app_id).await });
            }
            Action::ItemCopyFiles { items, reply } => self.answer(reply, async move { engine.copy_items(&items).await }),
            Action::ItemsReady { items, reply } => self.answer(reply, async move { engine.items_ready(&items).await }),
            Action::ItemsAt { paths, reply } => {
                let phone = self.focused().map(|phone| phone.id.clone()).unwrap_or_default();
                reply.send(paths.iter().map(|path| self.items.cache.item_at(path, &phone)).collect());
            }
            Action::ItemStream { item, reply } => self.answer(reply, async move { engine.stream_item(&item).await }),
            Action::ItemText { item, reply } => self.answer(reply, async move { engine.text_of(&item).await }),
            Action::StopWork { id } => parts.work.stop(&id),
            Action::ShowWork { id } => self.show_work(&id),
            Action::ClipboardFiles { reply } => self.answer(reply, async move {
                let mut files = engine.shell.clip_files().await;
                files.retain(|file| file.exists());
                files
            }),
            Action::SavedNames { names, reply } => reply.send(self.saved_names(names)),
            Action::LocalFiles { paths, reply } => reply.send(local_files(paths)),
            Action::FilesDownload { entries, replace, reply } => {
                self.answer(reply, async move { engine.download_files(entries, replace, source).await });
            }
            Action::FilesUpload { folder, paths, label, replace, reply } => {
                self.answer(reply, async move { engine.upload_files(&folder, paths, label, replace, source).await });
            }
            Action::Image { phone_id, image, reply } => self.answer(reply, async move { engine.picture(&phone_id, image).await }),

            Action::MediaSinks(sinks) => drop(lock(&self.sinks).insert(from, sinks)),
            Action::OpenMirror => self.front_or_open_mirror(),
            Action::MirrorHome(what) => {
                if !mirror {
                    self.mirror_do(what);
                }
            }
            Action::MirrorDelay { ms } => {
                if mirror {
                    let shown = lock(&self.mirror).delay.offer(ms.filter(|ms| ms.is_finite()), now());
                    if let Some(ms) = shown {
                        self.mirror_changed(MirrorChange::Delay(ms));
                    }
                    self.timers.mirror.notify_one();
                }
            }
            Action::MirrorSendFiles { paths, reply } if mirror => self.answer(reply, async move { engine.send_dropped(paths).await }),
            Action::MirrorSendFiles { reply, .. } => {
                reply.send(not_dropped("Not from the phone screen window."));
            }
            Action::MirrorCancelDrop => {
                if mirror {
                    self.cancel_drops();
                }
            }
            Action::MirrorSound { on } => {
                if mirror {
                    self.set_mirror_pref(PrefChange::Sound(on));
                }
            }
            Action::MirrorOnTop => {
                if mirror {
                    self.set_mirror_pref(PrefChange::OnTop(!self.mirror_prefs().on_top));
                }
            }
            Action::MirrorHideProtectionHint => {
                if mirror {
                    self.set_mirror_pref(PrefChange::ProtectionHint(false));
                }
            }
            Action::MirrorPrefs { reply } => reply.send(self.mirror_prefs()),
            Action::MirrorSetPrefs { patch, reply } => reply.send(if main { self.set_mirror_prefs(&patch) } else { self.mirror_prefs() }),
            Action::MirrorLayout { frame, turn } => {
                if mirror {
                    self.set_mirror_frame(frame, turn);
                }
            }
            Action::MirrorMenu { state, at } => {
                if mirror {
                    self.mirror_menu(&state, at);
                }
            }
            Action::MirrorShot { png, copy, reply } if mirror => self.answer(reply, async move { engine.mirror_shot(png, copy).await }),
            Action::MirrorDragShot { png, reply } if mirror => self.answer(reply, async move { engine.drag_shot(Arc::new(png)).await }),
            Action::MirrorShot { reply, .. } | Action::MirrorDragShot { reply, .. } => reply.send(false),
            Action::MirrorRecord { ext, reply } => {
                let began = mirror && lock(&parts.recording).begin(ext);
                if began {
                    self.mirror_changed(MirrorChange::Recording(Some(now())));
                }
                reply.send(began);
            }
            Action::MirrorRecordChunk { bytes, reply } => reply.send(mirror && lock(&parts.recording).chunk(&bytes)),
            Action::MirrorRecordEnd { keep, tell, reply } => {
                if !mirror {
                    return reply.send(None);
                }
                self.mirror_changed(MirrorChange::Recording(None));
                let saved = lock(&parts.recording).end(keep, tell);
                reply.send(saved);
            }
            Action::MirrorRecordShow => {
                if mirror {
                    lock(&parts.recording).show();
                }
            }
            Action::ControlTouch { phase, path } => {
                if mirror {
                    self.touch(phase, path, false);
                }
            }
            Action::ControlPinch { phase, path } => {
                if mirror {
                    self.touch(phase, path, true);
                }
            }
            Action::OpenCamera => parts.camera.open(),
            Action::CameraShot { mode, reply } => self.answer(reply, async move { engine.parts().camera.shot(mode, source).await }),
            Action::CameraLive { facing, max_size, reply } => {
                self.answer(reply, async move { engine.parts().camera.start(facing, max_size, source).await });
            }
            Action::VirtualCameraStatus { reply } => self.answer(reply, async move { engine.parts().camera.status().await }),
            Action::VirtualCamera { on, reply } => self.answer(reply, async move { engine.parts().camera.set_virtual(on).await }),

            Action::OpenBar => {
                self.used(UsageFeature::AskBar, source);
                self.toggle_bar();
            }
            Action::HideBar => self.hide(WindowKind::Bar),
            Action::ResizeBar { height } => self.resize_bar(height),
            Action::BarData { reply } => reply.send(Arc::new(self.bar_data())),
            Action::BarRun { action, reply } => {
                let Some(action) = allowed(action) else {
                    return reply.send(BarOutcome { ok: false, msg: Some("That does not work here".into()), stay: Some(true) });
                };
                tokio::task::spawn_local(async move { reply.send(run_bar_action(action, &BarRunner { engine, from }).await) });
            }
            Action::BarRemember(change) => self.remember_row(change),
            Action::BarTimes(times) => lock(&self.bar).times.add(&times),
            Action::Stats { reply } => {
                let link = self.focused().and_then(|phone| phone.link.connects().text(None)).unwrap_or_default();
                let bar = lock(&self.bar).times.text();
                reply.send([bar, parts.agents.stats(), link]);
            }

            Action::OpenMain { view } => {
                self.hide(WindowKind::Bar);
                self.show_main(view, None);
            }
            Action::CloseWindow => match from {
                WindowKind::Main => self.window_changed(from, crate::shell::WindowChange::CloseAsked),
                WindowKind::Mirror => self.close_mirror(),
                _ => self.close(from),
            },
            Action::TestNotice => self.test_notice(),
            Action::NotifOpen { phone_id, key, target, reply } => {
                let on_phone = target == OpenWhere::Phone;
                self.used(if on_phone { UsageFeature::NotifOpenPhone } else { UsageFeature::NotifOpenHere }, source);
                self.answer(reply, async move { engine.open_notif(&phone_id, &key, target).await });
            }
            Action::TextBack { address, name } => {
                let unshared = self.focused().and_then(|phone| phone.link.phone().unshared).unwrap_or_default();
                if can_text_back(&unshared) {
                    self.used(UsageFeature::TextBack, UsageSource::Call);
                    self.show_main(Some(View::Messages), Some(PushEvent::Compose { address, name, thread_id: None }));
                }
            }
            Action::OpenExternal { url } => {
                if is_web_link(&url) {
                    self.shell.open_url(&url);
                }
            }
            Action::OpenExtensionFolder => self.show_folder(self.about.extension.clone()),
            Action::OpenLocalNetworkSettings => {
                if self.about.os == OsName::Darwin {
                    self.shell.open_url(LOCAL_NETWORK_SETTINGS);
                }
            }
            Action::MuteBanners { pkg, app_name, on } => {
                if !pkg.is_empty() {
                    self.mute_app(&pkg, &app_name, on);
                }
            }
            Action::BannerMenu { id } => self.banner_menu(&id),
            Action::Banner { id, what, reply } => self.banner_do(&id, what, reply),
            Action::BannerHeight { height } => self.banner_height(height),
            Action::BannerFocus { on } => self.banner_focus(on),
            Action::BannerMouse { on } => self.banner_mouse(on),

            Action::DesktopTime { days, reply } => reply.send(parts.activity.days(days)),
            Action::DesktopApps { reply } => reply.send(self.desktop_apps()),
            Action::CallAudioStatus { reply } => self.answer(reply, async move { engine.parts().call_audio.status().await }),
            Action::CallAudioSetup { reply } => self.answer(reply, async move { engine.parts().call_audio.setup().await }),
            Action::PhoneMicStatus { reply } => self.answer(reply, async move { engine.parts().mic.status() }),
            Action::PhoneMicInstall { install, reply } => self.answer(reply, async move {
                let mic = &engine.parts().mic;
                if install { mic.install().await } else { mic.uninstall().await }
            }),
            Action::PhoneMicToggle { on, reply } => {
                let link = self.focused_link();
                self.answer(reply, async move { engine.parts().mic.ask(link.as_ref(), on).await });
            }
            Action::PhoneHeadsetStatus { reply } => {
                let (auto, link) = (self.settings().headset_auto, self.focused_link());
                self.answer(reply, async move { engine.parts().headset.status(auto, link.as_ref()) });
            }
            Action::PhoneHeadsetInstall { install, reply } => self.answer(reply, async move {
                let headset = &engine.parts().headset;
                if install { headset.install().await } else { headset.uninstall().await }
            }),
            Action::PhoneHeadsetToggle { on, reply } => {
                let link = self.focused_link();
                self.answer(reply, async move { engine.parts().headset.toggle(link.as_ref(), on).await });
            }
            Action::CacheSize { reply } => self.answer(reply, async move { engine.parts().disk.size().await }),
            Action::CacheClear { reply } => {
                self.used(UsageFeature::CacheClear, source);
                self.answer(reply, async move {
                    engine.parts().disk.clear().await;
                    engine.edit_bar(|bar| bar.clear_answers(now()));
                });
            }
            Action::CachedAnswers { reply } => {
                let ids: Vec<String> = self.paired().iter().map(|phone| phone.id.clone()).collect();
                self.answer(reply, async move { engine.parts().disk.all_answers(&ids).await });
            }
            Action::KeepPref { key, value } => self.keep_pref(key, value),
            Action::UpdateCheck => {
                if main {
                    let what = parts.updates.item().does.unwrap_or(calm_logic_host::updates::UpdateDo::Check);
                    self.spawn(async move { engine.update_picked(what).await });
                }
            }
            Action::WhatsNew => {
                if main {
                    self.whats_new();
                }
            }
            Action::CopyDiagnostics => {
                if main {
                    self.copy_diagnostics();
                }
            }
            Action::Track(feature) => self.used(feature, source),

            Action::HistorySearch { query, reply } => self.answer(reply, async move { engine.parts().history.search(query).await }),
            Action::HistoryEntry { id, text, reply } => {
                self.answer(reply, async move { engine.parts().history.entry(&id, &text.unwrap_or_default()).await });
            }
            Action::HistoryStats { reply } => self.answer(reply, async move { engine.parts().history.stats().await }),
            Action::HistoryClear { reply } => self.answer(reply, async move { engine.parts().history.clear().await }),
            Action::HistoryForget { pkg, reply } => self.answer(reply, async move { engine.parts().history.forget(&pkg).await }),

            Action::AgentAdd { name, app, reply } => reply.send(main.then(|| self.add_agent(&name, app))),
            Action::AgentRemove { id, from_app, reply } => {
                if main {
                    self.answer(reply, async move { engine.remove_agent(&id, from_app).await });
                }
            }
            Action::AgentApps { reply } => {
                if main {
                    self.spawn(async move { reply.send(tokio::task::spawn_blocking(install::agent_apps).await.unwrap_or_default()) });
                }
            }
            Action::AgentInstall { app, token, reply } if main => {
                self.answer(reply, async move { engine.install_agent(app, &token.0).await });
            }
            Action::AgentUninstall { app, reply } if main => self.answer(reply, async move { engine.uninstall_agent(app).await }),
            Action::UnlockSetup { password, reply } if main => self.answer(reply, async move {
                let done = engine.parts().unlock.setup(Zeroizing::new(password.0)).await;
                engine.changed();
                done
            }),
            Action::UnlockForget { reply } => {
                if main {
                    parts.unlock.forget();
                    self.changed();
                    reply.send(());
                }
            }
            Action::SudoInstall { reply } if main => self.answer(reply, async move {
                let done = engine.parts().unlock.sudo_install().await;
                engine.changed();
                done
            }),
            Action::SudoUninstall { reply } if main => self.answer(reply, async move {
                let done = engine.parts().unlock.sudo_uninstall().await;
                engine.changed();
                done
            }),
            Action::AuthInstall { reply } if main => self.answer(reply, async move {
                let done = engine.parts().unlock.auth_install().await;
                engine.changed();
                done
            }),
            Action::AuthUninstall { reply } if main => self.answer(reply, async move {
                let done = engine.parts().unlock.auth_uninstall().await;
                engine.changed();
                done
            }),
            // Only Settings may change what agents and the phone can do here.
            Action::AgentInstall { reply, .. } => reply.send(failed("Install works only from Settings")),
            Action::AgentUninstall { reply, .. } => reply.send(failed("Remove works only from Settings")),
            Action::UnlockSetup { reply, .. } | Action::SudoInstall { reply } | Action::AuthInstall { reply } => {
                reply.send(failed("Set it up from Settings"));
            }
            Action::SudoUninstall { reply } | Action::AuthUninstall { reply } => reply.send(failed("Turn it off from Settings")),
        }
    }

    fn tell_phone(&self, t: &str, params: Value) {
        if let Some((_, peer)) = self.focused_peer() {
            peer.send(t, params);
        }
    }

    fn dismiss(&self, key: &str) {
        let Some(phone) = self.focused() else { return };
        self.tell_phone("notif.dismiss", json!({ "key": key }));
        phone.link.edit_live(|live| live.notifications.retain(|notif| notif.key != key));
        self.close_shown(key);
        self.changed();
    }

    /// A reply or text from a page: held when the phone is away and nothing went out.
    async fn reply_send(self: &Here, from: WindowKind, send: HeldSend) -> Answer<Sent> {
        let phone = self.focused().ok_or_else(not_connected)?;
        let (t, params) = request_of(&send);
        match self.request_for(from, t, params, None).await {
            Ok(_) => Ok(Sent::Now),
            Err(refused) if never_sent(&refused) => {
                self.hold(&phone.id, send);
                Ok(Sent::Held)
            }
            Err(refused) => Err(refused),
        }
    }

    fn focused_link(self: &Here) -> Option<calm_devices::phone::Link> {
        self.focused().map(|phone| DeviceLink::of(self, &phone))
    }

    fn show_folder(self: &Here, folder: PathBuf) {
        let engine = self.clone();
        self.spawn(async move {
            engine.shell.open_path(folder).await;
        });
    }

    /// Sent at once and in order, with no answer: a move or a release of what is on the phone screen.
    fn touch(&self, phase: TouchPhase, path: Vec<f64>, pinch: bool) {
        let Some(peer) = self.mirror_peer() else { return };
        fn send<R: Request>(peer: &calm_core::peer::Peer, event: Option<R>) {
            if let Some(event) = event {
                peer.send(R::T, event);
            }
        }
        if pinch {
            send(&peer, calm_logic_input::pinch::pinch_event(phase, path));
        } else {
            send(&peer, calm_logic_input::touch::touch_event(phase, path));
        }
    }

    fn remember_row(self: &Here, change: MemoryChange) {
        let fits = |id: &str| !id.is_empty() && id.chars().count() <= MAX_ROW_ID;
        let change = match change {
            MemoryChange::Pick { id, prefix, .. } if fits(&id) && prefix.chars().count() <= MAX_PREFIX => {
                MemoryChange::Pick { id, prefix, at: now() }
            }
            MemoryChange::Pin { id, on } if fits(&id) => MemoryChange::Pin { id, on },
            MemoryChange::Hide { id } if fits(&id) => MemoryChange::Hide { id },
            MemoryChange::Clear => {
                let engine = self.clone();
                self.spawn(async move { engine.clear_bar_keys().await });
                MemoryChange::Clear
            }
            _ => return,
        };
        self.edit_bar(|bar| bar.remember(&change, now()));
    }

    /// The apps someone used here, for the list of what deep mode closes, without CalmOS itself.
    fn desktop_apps(&self) -> Vec<String> {
        let own = std::env::current_exe().ok().and_then(|path| Some(path.file_stem()?.to_string_lossy().to_lowercase()));
        let mut apps = self.parts().activity.known_apps();
        apps.retain(|app| {
            let app = app.to_lowercase();
            !["calmos", "calmos dev", "electron"].contains(&app.as_str()) && own.as_ref() != Some(&app)
        });
        apps
    }
}
