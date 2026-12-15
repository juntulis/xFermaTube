package me.aap.fermata.addon.web.yt;

import android.webkit.WebResourceResponse;

import androidx.annotation.Nullable;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * xFermaTube Projection: the YouTube page's sound for the car with no helper (see XfPlayerSound).
 * <p>
 * The page's sound already runs through our Web Audio graph (the equaliser). While the car asks
 * for it, the graph's end goes to a tap instead of the phone's output: the tap hands the samples
 * (16-bit stereo) to {@link YoutubeWebAudioBridge} over the page's message port, and the phone
 * stays quiet. The tap is an AudioWorklet (its module is served on the page's own origin, the only
 * place the page's content policy lets one load from), or a ScriptProcessor where that fails.
 */
final class YoutubeCarSound {
	/** The page-side name of the message port. */
	static final String PORT = "xfCarSound";
	static final String MODULE_PATH = "/xf-car-sound-worklet.js";

	private YoutubeCarSound() {
	}

	/** The worklet: collects 2048 frames (as the car's own messages), hands them to the page. */
	static final String MODULE = """
			class XfCarSound extends AudioWorkletProcessor {
			  constructor() {
			    super(); this.b = new Int16Array(4096); this.n = 0; this.on = false;
			    var me = this;
			    this.port.onmessage = function(e){ me.on = e.data === true; me.n = 0; };
			  }
			  process(inputs) {
			    if (!this.on) return true;
			    var i = inputs[0], l = i && i[0], r = (i && i[1]) || l, len = l ? l.length : 128;
			    var b = this.b, n = this.n;
			    for (var k = 0; k < len; k++) {
			      var x = l ? l[k] : 0, y = r ? r[k] : 0;
			      b[n++] = x <= -1 ? -32768 : x >= 1 ? 32767 : Math.round(x * 32767);
			      b[n++] = y <= -1 ? -32768 : y >= 1 ? 32767 : Math.round(y * 32767);
			      if (n === 4096) {
			        this.port.postMessage(b.buffer, [b.buffer]);
			        b = this.b = new Int16Array(4096);
			        n = 0;
			      }
			    }
			    this.n = n;
			    return true;
			  }
			}
			registerProcessor('xf-car-sound', XfCarSound);
			""";

	/**
	 * The page side, part of the bridge's document-start script (its `generation`, `disposed` and
	 * `tapRate` are in scope). An owner is one video's graph: `tapRoute` moves its end between the
	 * phone's output and the tap.
	 */
	static final String JS = """
			  var TAP_PORT = 'xfCarSound', TAP_MODULE = '/xf-car-sound-worklet.js', owners = [];
			  var tapSay = function(owner, state){
			    try {
			      var p = window[TAP_PORT];
			      if (p) p.postMessage(JSON.stringify({v:1, g:generation, t:'tap', s:state,
			        k:owner.tapKind || '', r:owner.context.sampleRate}));
			    } catch(_) {}
			  };
			  var tapHand = function(owner, buffer){
			    // One video at a time: an older one would mix its silence into the car's stream.
			    if (!owner.tapOn || owner !== active) return;
			    try { var p = window[TAP_PORT]; if (p) p.postMessage(buffer); } catch(_) {}
			  };
			  var tapSample = function(x){ return x <= -1 ? -32768 : x >= 1 ? 32767 : Math.round(x * 32767); };
			  var tapScript = function(owner){
			    var node = owner.context.createScriptProcessor(2048, 2, 2);
			    node.onaudioprocess = function(e){
			      if (!owner.tapOn || owner !== active) return;
			      var input = e.inputBuffer, l = input.getChannelData(0);
			      var r = input.numberOfChannels > 1 ? input.getChannelData(1) : l;
			      var out = new Int16Array(l.length * 2);
			      for (var i = 0, j = 0; i < l.length; i++) { out[j++] = tapSample(l[i]); out[j++] = tapSample(r[i]); }
			      tapHand(owner, out.buffer);
			    };
			    return node;
			  };
			  var tapMake = function(owner, done){
			    var finished = false;
			    var finish = function(node, kind){
			      if (finished) return;
			      finished = true;
			      owner.tapKind = kind;
			      done(node);
			    };
			    var script = function(){
			      if (finished) return;
			      var node = null;
			      try { node = tapScript(owner); } catch(_) {}
			      finish(node, 'script');
			    };
			    try {
			      var worklet = owner.context.audioWorklet;
			      if (!worklet || !window.AudioWorkletNode) { script(); return; }
			      setTimeout(script, 3000);
			      worklet.addModule(location.origin + TAP_MODULE).then(function(){
			        if (finished) return;
			        var node = null;
			        try {
			          node = new AudioWorkletNode(owner.context, 'xf-car-sound', {numberOfInputs:1, numberOfOutputs:1,
			            outputChannelCount:[2], channelCount:2, channelCountMode:'explicit'});
			          node.port.onmessage = function(e){ tapHand(owner, e.data); };
			          node.onprocessorerror = function(){ tapFail(owner); };
			        } catch(_) { script(); return; }
			        finish(node, 'worklet');
			      }, script);
			    } catch(_) { script(); }
			  };
			  var tapSwitch = function(owner, on){
			    try { if (owner.tap && owner.tap.port) owner.tap.port.postMessage(on); } catch(_) {}
			  };
			  // Back to the phone's own output, for good on this video: silence in both places is the worst.
			  var tapFail = function(owner){
			    owner.tapWant = false; owner.tapOn = false; owner.tapFailed = true;
			    tapSwitch(owner, false);
			    try { if (owner.tap) owner.output.disconnect(owner.tap); } catch(_) {}
			    try { owner.output.connect(owner.context.destination); } catch(_) {}
			    tapSay(owner, 'failed');
			  };
			  var tapRoute = function(owner){
			    if (!owner) return;
			    var asked = tapRate > 0 && !disposed && !owner.tapFailed;
			    var want = asked && owner.context.sampleRate === tapRate;
			    if (asked && !want && !owner.tapRefused) { owner.tapRefused = true; tapSay(owner, 'rate'); }
			    if (!!owner.tapWant === want) return;
			    owner.tapWant = want;
			    var out = owner.output, phone = owner.context.destination;
			    var fail = function(){ tapFail(owner); };
			    var join = function(){
			      if (!owner.tapWant || !owner.tap) return;
			      try { out.connect(owner.tap); } catch(_) { fail(); return; }
			      tapSwitch(owner, true);
			      owner.tapOn = true;
			      tapSay(owner, 'on');
			    };
			    if (!want) {
			      owner.tapOn = false;
			      tapSwitch(owner, false);
			      try { if (owner.tap) out.disconnect(owner.tap); } catch(_) {}
			      try { out.connect(phone); } catch(_) {}
			      tapSay(owner, 'off');
			      return;
			    }
			    // Quiet on the phone at once: the tap takes a moment to load, and the phone must not blip.
			    try { out.disconnect(phone); } catch(_) {}
			    if (owner.tap) { join(); return; }
			    if (owner.tapLoading) return;
			    owner.tapLoading = true;
			    tapMake(owner, function(node){
			      owner.tapLoading = false;
			      if (!node) { fail(); return; }
			      // The tap plays nothing itself; it is joined to the output only so the graph keeps running it.
			      try { node.connect(phone); } catch(_) { fail(); return; }
			      owner.tap = node;
			      join();
			    });
			  };
			  var tapAll = function(){ for (var i = 0; i < owners.length; i++) tapRoute(owners[i]); };
			""";

	static String setTapSource(long generation, int rate) {
		return "(function(){var b=window.__fermataYoutubeWebAudioV1;return !!(b&&b.version===1&&" +
				"b.setCarTap(" + generation + "," + rate + "));})();";
	}

	/** Whether [url] is the worklet's module on one of the two YouTube origins. */
	static boolean isModuleUrl(@Nullable String url) {
		if (!YoutubeWebAudioBridge.isHostedDocument(url)) return false;
		try {
			URI uri = new URI(url);
			return MODULE_PATH.equals(uri.getRawPath()) && (uri.getRawQuery() == null) &&
					(uri.getRawFragment() == null) && (uri.getRawUserInfo() == null);
		} catch (URISyntaxException ignored) {
			return false;
		}
	}

	static WebResourceResponse moduleResponse() {
		return new WebResourceResponse("text/javascript", "utf-8", 200, "OK",
				Map.of("Cache-Control", "no-store"),
				new ByteArrayInputStream(MODULE.getBytes(StandardCharsets.UTF_8)));
	}

	/** A word of the page's report as it may go to the log: only the ones we know. */
	static String known(@Nullable String word, String... words) {
		for (String w : words) if (w.equals(word)) return w;
		return "?";
	}
}
