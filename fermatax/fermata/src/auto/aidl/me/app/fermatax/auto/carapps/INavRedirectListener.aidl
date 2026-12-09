package me.app.fermatax.auto.carapps;

/** Told by the car apps server when it sent the assistant's Google Maps navigation to Waze on the side display. */
oneway interface INavRedirectListener {
    void onRedirected(boolean ok);
}
