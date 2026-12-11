package com.vkpdeveloper.ftw.link.calls;

import com.vkpdeveloper.ftw.link.calls.ICallsListener;

// Call history from CalmOS Link, which holds READ_CALL_LOG so the launcher
// never does. Shapes are the `calllog` messages of docs/companion-protocol.md,
// as JSON text. Errors come back as {"error":{"code":"denied|failed","msg":"..."}}.
interface ICallsLink {
    // True while Link's Call history switch is on and Android granted the call log.
    boolean ready();
    // {"calls":[...]}, newest first; before is a time in ms, 0 for newest.
    String history(long before, int limit);
    void listen(ICallsListener listener);
    void unlisten(ICallsListener listener);
}
