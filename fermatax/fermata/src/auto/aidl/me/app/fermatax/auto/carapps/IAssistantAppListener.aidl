package me.app.fermatax.auto.carapps;

/** Told by the car apps server when it moved an app the voice assistant opened to the side display. */
oneway interface IAssistantAppListener {
    void onAppMoved(String pkg);
}
