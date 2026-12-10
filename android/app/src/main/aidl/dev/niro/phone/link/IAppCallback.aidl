package dev.niro.phone.link;

/** Implemented by the Niro app; called by the helper. */
oneway interface IAppCallback {
    /** A JSON message from the Mac that the helper doesn't handle itself (anything but clips). */
    void onMessage(String json);
    void onMacConnectionChanged(boolean connected);
}
