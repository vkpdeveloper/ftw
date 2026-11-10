package com.vkpdeveloper.ftw.link.sms;

import com.vkpdeveloper.ftw.link.sms.ISmsListener;

// What CalmOS Link offers the launcher. Shapes are the `sms` messages of
// docs/companion-protocol.md, as JSON text. Errors come back as
// {"error":{"code":"denied|failed|not_found","msg":"..."}}.
interface ISmsLink {
    // True while the switch is on and Android granted the SMS permissions.
    boolean ready();
    // {"threads":[...]}
    String threads(int limit);
    // {"messages":[...]}; before is a time in ms, 0 for newest.
    String messages(long threadId, long before, int limit);
    // {} or an error.
    String send(String address, String body);
    void listen(ISmsListener listener);
    void unlisten(ISmsListener listener);
}
