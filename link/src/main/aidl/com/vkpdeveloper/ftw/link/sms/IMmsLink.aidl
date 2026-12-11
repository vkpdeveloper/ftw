package com.vkpdeveloper.ftw.link.sms;

// Picture and group texts (MMS) from CalmOS Link. Reading them comes with
// ISmsLink's threads and messages; this adds their attachments and sending.
// Errors come back as {"error":{"code":"denied|failed|not_found","msg":"..."}}.
interface IMmsLink {
    // Same as ISmsLink.ready().
    boolean ready();
    // {"partId","mime","name"?,"size"} for one attachment, or an error.
    String partInfo(long partId);
    // The attachment's bytes, or null when it is gone or texts are off.
    ParcelFileDescriptor part(long partId);
    // The largest picture text the carrier takes, in bytes.
    int maxSize();
    // Sends one MMS. request: {"addresses":[...],"body":"...","parts":[{"mime","name","size"}]};
    // data holds the parts' bytes one after another, in that order. {} or an error.
    String send(String request, in ParcelFileDescriptor data);
}
