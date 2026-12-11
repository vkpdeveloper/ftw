package com.vkpdeveloper.ftw.link.calls;

oneway interface ICallsListener {
    // The call log changed: a call ended, or one was deleted.
    void onChanged();
    // The switch or the permission changed.
    void onReadyChanged(boolean ready);
}
