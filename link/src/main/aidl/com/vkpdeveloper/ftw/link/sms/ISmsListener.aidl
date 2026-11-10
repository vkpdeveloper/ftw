package com.vkpdeveloper.ftw.link.sms;

oneway interface ISmsListener {
    // A message as JSON: {id, threadId, address, body, time, out}.
    void onMessage(String message);
    // The switch or a permission changed.
    void onReadyChanged(boolean ready);
}
