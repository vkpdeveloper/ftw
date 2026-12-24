//! Follows what one phone's link tells.

use std::sync::Arc;
use std::time::Duration;

use calm_link::{LinkEvent, LinkEvents};
use tokio::time::{MissedTickBehavior, interval};

use crate::engine::Here;
use crate::phones::Paired;

/// How often a move to a better route looks whether the share, recording or live camera it waits for has ended.
const HELD_LOOK: Duration = Duration::from_secs(1);

/// Until the phone is removed here, or paired again.
pub(crate) async fn follow(engine: Here, phone: Arc<Paired>, mut events: LinkEvents) {
    let mut look = interval(HELD_LOOK);
    look.set_missed_tick_behavior(MissedTickBehavior::Delay);
    loop {
        let event = tokio::select! {
            biased;
            event = events.recv() => event,
            () = phone.over.notified() => None,
            _ = look.tick(), if phone.link.is_route_held() => {
                phone.link.release_held();
                continue;
            }
        };
        match event {
            None => return,
            Some(LinkEvent::Connected { peer, hello }) => engine.connected(&phone, &peer, &hello),
            Some(LinkEvent::Message { peer, message }) => engine.phone_said(&phone, &peer, message),
            Some(LinkEvent::Disconnected { peer, .. }) => engine.disconnected(&phone, &peer),
            Some(LinkEvent::Changed) => engine.changed(),
            Some(LinkEvent::Unpaired) => engine.remove_phone(&phone.id),
            Some(LinkEvent::PhoneUpdated(_)) => {
                engine.save_phones();
                engine.changed();
            }
            // The look above takes it from here.
            Some(LinkEvent::Held) => look.reset(),
        }
    }
}
