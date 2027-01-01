package me.aap.fermata.xf;

import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.Base64;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static android.text.InputType.TYPE_CLASS_TEXT;
import static android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD;

import me.aap.fermata.R;
import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.utils.app.App;
import me.aap.utils.function.Supplier;
import me.aap.utils.pref.PreferenceStore.Pref;
import me.aap.utils.ui.UiUtils;

/**
 * Settings > Car connection > Phone certificate: the user imports the phone certificate a strict
 * head unit accepts, instead of our generated self-signed one. Files are written where the
 * projection module's PhoneCertificates reads them (filesDir/{@link #DIR}, one folder per
 * certificate with chain.pem + PKCS#8 key.pem); this side only writes, that side only reads, so the
 * main build needs no dependency on the projection module.
 *
 * <p>The usual input is two PEM files picked together: the certificate (certificate.pem) and its
 * private key (private-key.pem, PKCS#8 "BEGIN PRIVATE KEY" or the older "BEGIN RSA/EC PRIVATE
 * KEY"). One PEM file holding both, or a PKCS#12 bundle (.p12/.pfx, with its password), work too.
 * When only one half was picked, the picker opens again for the other half.
 */
public final class XfCarCert {
	/** Shared with the projection module's PhoneCertificates. */
	public static final String DIR = "xf-car-certs";
	private static final String GENERATED_DIR = "_generated";

	private XfCarCert() {
	}

	/** User-imported certificate names, newest folder name order; the generated one is not listed. */
	public static List<String> entries(Context ctx) {
		File dir = new File(ctx.getFilesDir(), DIR);
		File[] dirs = dir.listFiles(f -> f.isDirectory() && !f.getName().equals(GENERATED_DIR));
		List<String> names = new ArrayList<>();
		if (dirs != null) {
			java.util.Arrays.sort(dirs, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
			for (File d : dirs) if (new File(d, "chain.pem").isFile()) names.add(d.getName());
		}
		return names;
	}

	/** An imported certificate; {@code notAfter}: when it ends (ms), 0 if its file can't be read. */
	public record Info(String name, long notAfter) {
		boolean expired(long now) {
			return (notAfter != 0) && (notAfter <= now);
		}
	}

	/**
	 * The imported certificates in the order they are offered to the car: those that have expired come last (as
	 * PhoneCertificates.offerOrder has it). Only the certificate is read, never its private key.
	 */
	public static List<Info> infos(Context ctx, long now) {
		List<Info> l = new ArrayList<>();
		File dir = new File(ctx.getFilesDir(), DIR);
		for (String name : entries(ctx)) l.add(new Info(name, notAfter(new File(new File(dir, name), "chain.pem"))));
		l.sort((a, b) -> Boolean.compare(a.expired(now), b.expired(now))); // stable: by name within each half
		return l;
	}

	private static long notAfter(File chain) {
		try (InputStream in = new java.io.FileInputStream(chain)) {
			// The first one is the phone's own (store() puts it there); the rest are its issuers.
			return ((X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(in)).getNotAfter().getTime();
		} catch (Exception e) {
			return 0;
		}
	}

	/** Settings: "Valid until 31 Dec 2026" or "Expired on 31 Dec 2026…"; "" when the date is unknown. */
	public static String validity(Context ctx, Info c, long now) {
		if (c.notAfter() == 0) return "";
		return ctx.getString(c.expired(now) ? R.string.xf_cert_expired_on : R.string.xf_cert_valid_until,
				date(c.notAfter()));
	}

	static String date(long ms) {
		return java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(new java.util.Date(ms));
	}

	public static void remove(Context ctx, String name) {
		// The name as listed: safe() would cut a long one's " (2)" off and take the other certificate.
		if (entries(ctx).contains(name)) deleteRecursively(new File(new File(ctx.getFilesDir(), DIR), name));
	}

	/** What the user has picked so far: the two halves may come from one pick or from two. */
	private static final class Parts {
		final List<X509Certificate> chain = new ArrayList<>();
		@Nullable String keyPem;
		@Nullable String name;
	}

	/**
	 * Picks the certificate and the private key files (both at once), imports them, then runs
	 * [done] on the main thread.
	 */
	public static void importFrom(MainActivityDelegate activity, Runnable done) {
		pick(activity, new Parts(), done);
	}

	private static void pick(MainActivityDelegate activity, Parts parts, Runnable done) {
		Context ctx = activity.getContext();
		activity.startActivityForResult(() -> new Intent(Intent.ACTION_OPEN_DOCUMENT)
				.setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
				.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)).onCompletion((data, err) -> {
			if (err != null) {
				UiUtils.showAlert(ctx, ctx.getString(R.string.xf_cert_import_failed, message(err)));
				return;
			}
			List<Uri> uris = pickedUris(data);
			if (uris.isEmpty()) return; // cancelled
			try {
				for (Uri uri : uris) {
					String name = fileName(ctx, uri);
					byte[] bytes;
					try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
						if (in == null) throw new IOException(name + ": can't open the file");
						bytes = readAll(in);
					}
					if (looksLikePkcs12(name, bytes)) {
						askPasswordAndImport(activity, name, bytes, done);
						return;
					}
					addPart(parts, name, bytes);
				}
			} catch (Exception e) {
				UiUtils.showAlert(ctx, ctx.getString(R.string.xf_cert_import_failed, message(e)));
				return;
			}
			if (parts.chain.isEmpty()) {
				UiUtils.showInfo(ctx, R.string.xf_cert_pick_cert).onSuccess(v -> pick(activity, parts, done));
			} else if (parts.keyPem == null) {
				UiUtils.showInfo(ctx, R.string.xf_cert_pick_key).onSuccess(v -> pick(activity, parts, done));
			} else {
				String keyPem = parts.keyPem;
				importAsync(ctx, () -> store(ctx, parts.name, parts.chain, parsePrivateKey(keyPem, parts.chain)), done);
			}
		});
	}

	private static List<Uri> pickedUris(@Nullable Intent data) {
		List<Uri> uris = new ArrayList<>();
		if (data == null) return uris;
		ClipData clip = data.getClipData();
		if (clip != null) {
			for (int i = 0; i < clip.getItemCount(); i++) {
				Uri u = clip.getItemAt(i).getUri();
				if (u != null) uris.add(u);
			}
		}
		if (uris.isEmpty() && data.getData() != null) uris.add(data.getData());
		return uris;
	}

	/** Sorts one picked file into the certificate and/or the key half. */
	private static void addPart(Parts parts, String name, byte[] bytes) throws Exception {
		String text = new String(bytes, StandardCharsets.UTF_8);
		boolean cert = text.contains("-----BEGIN CERTIFICATE-----") || isDer(bytes);
		boolean key = KEY_BLOCK.matcher(text).find();
		if (!cert && !key) throw new IOException(name + ": neither a certificate nor a private key");
		if (cert) {
			List<X509Certificate> certs = parseCerts(bytes);
			if (certs.isEmpty()) throw new IOException(name + ": no certificate in the file");
			parts.chain.addAll(certs);
			if (parts.name == null) parts.name = name;
		}
		if (key) parts.keyPem = text;
	}

	private static final Pref<Supplier<String>> P12_PASSWORD = Pref.s("xf_p12_password");

	private static void askPasswordAndImport(MainActivityDelegate activity, String name, byte[] bytes, Runnable done) {
		Context ctx = activity.getContext();
		UiUtils.queryPrefs(ctx, R.string.xf_cert_p12_password, (store, set) -> set.addStringPref(o -> {
			o.store = store;
			o.pref = P12_PASSWORD;
			o.title = R.string.xf_cert_p12_password;
			o.inputType = TYPE_CLASS_TEXT | TYPE_TEXT_VARIATION_PASSWORD;
		}), null).onCompletion((store, err) -> {
			if (err != null || store == null) return; // cancelled
			String pw = store.getStringPref(P12_PASSWORD);
			String password = pw == null ? "" : pw;
			importAsync(ctx, () -> importPkcs12(ctx, name, bytes, password), done);
		});
	}

	private interface Import {
		String run() throws Exception;
	}

	private static void importAsync(Context ctx, Import task, Runnable done) {
		App.get().execute(task::run).main().onCompletion((written, err) -> {
			if (err != null) {
				UiUtils.showAlert(ctx, ctx.getString(R.string.xf_cert_import_failed, message(err)));
			} else {
				UiUtils.showInfo(ctx, ctx.getString(R.string.xf_cert_import_ok, written));
				done.run();
			}
		});
	}

	/** Reads the key and its chain out of a PKCS#12 bundle and stores them. Off the main thread. */
	private static String importPkcs12(Context ctx, String fileName, byte[] bytes, String password)
			throws Exception {
		KeyStore ks = KeyStore.getInstance("PKCS12");
		ks.load(new ByteArrayInputStream(bytes), password.toCharArray());
		String alias = null;
		for (java.util.Enumeration<String> e = ks.aliases(); e.hasMoreElements(); ) {
			String a = e.nextElement();
			if (ks.isKeyEntry(a)) { alias = a; break; }
		}
		if (alias == null) throw new IOException("no private key in the PKCS#12 file");
		PrivateKey key = (PrivateKey) ks.getKey(alias, password.toCharArray());
		java.security.cert.Certificate[] cc = ks.getCertificateChain(alias);
		List<X509Certificate> chain = new ArrayList<>();
		if (cc != null) for (java.security.cert.Certificate c : cc) chain.add((X509Certificate) c);
		if (chain.isEmpty()) throw new IOException("no certificate in the PKCS#12 file");
		return store(ctx, fileName, chain, key);
	}

	/**
	 * Writes the certificate where the projection module reads it; returns the stored name. The
	 * certificate the key belongs to goes first (the leaf), whatever the order in the file was.
	 */
	private static String store(Context ctx, @Nullable String fileName, List<X509Certificate> chain,
															PrivateKey key) throws Exception {
		int leaf = -1;
		for (int i = 0; i < chain.size() && leaf < 0; i++) if (isPair(key, chain.get(i))) leaf = i;
		if (leaf < 0) throw new IOException("the private key does not belong to this certificate");
		List<X509Certificate> ordered = new ArrayList<>(chain);
		ordered.add(0, ordered.remove(leaf));
		File d = newDir(ctx, baseName(fileName == null ? "certificate" : fileName));
		try {
			writePem(new File(d, "chain.pem"), "CERTIFICATE", ordered);
			writeKeyPem(new File(d, "key.pem"), key);
		} catch (Exception e) {
			deleteRecursively(d);
			throw e;
		}
		return d.getName();
	}

	// ---- parsing helpers ----

	private static final Pattern KEY_BLOCK = Pattern.compile(
			"-----BEGIN ((?:RSA |EC |ENCRYPTED )?PRIVATE KEY)-----(.*?)-----END \\1-----", Pattern.DOTALL);

	/** PEM (one or more certificates) or a single DER certificate. */
	private static List<X509Certificate> parseCerts(byte[] data) throws Exception {
		List<X509Certificate> out = new ArrayList<>();
		for (java.security.cert.Certificate c :
				CertificateFactory.getInstance("X.509").generateCertificates(new ByteArrayInputStream(data))) {
			out.add((X509Certificate) c);
		}
		return out;
	}

	private static boolean isDer(byte[] bytes) {
		return bytes.length > 0 && bytes[0] == 0x30;
	}

	/**
	 * PKCS#8 ("BEGIN PRIVATE KEY") as is; the older PKCS#1 / SEC1 forms ("BEGIN RSA PRIVATE KEY",
	 * "BEGIN EC PRIVATE KEY") are wrapped into PKCS#8 with the algorithm identifier of the
	 * certificate's public key, which is exactly what the wrapper needs (RSA, or EC with its curve).
	 */
	private static PrivateKey parsePrivateKey(String pem, List<X509Certificate> chain) throws Exception {
		Matcher m = KEY_BLOCK.matcher(pem);
		if (!m.find()) throw new IOException("no private key in the file");
		String type = m.group(1);
		String body = m.group(2);
		if (type.startsWith("ENCRYPTED") || body.contains("ENCRYPTED")) {
			throw new IOException("the private key is password-protected; a key without a password is needed");
		}
		byte[] der = Base64.decode(body.replaceAll("\\s", ""), Base64.DEFAULT);
		if (type.equals("PRIVATE KEY")) return pkcs8Key(der, null);
		String alg = type.startsWith("RSA") ? "RSA" : "EC";
		Exception last = null;
		for (X509Certificate c : chain) {
			if (!alg.equals(c.getPublicKey().getAlgorithm())) continue;
			try {
				byte[] spki = c.getPublicKey().getEncoded();
				int seq = headerLen(spki, 0); // SubjectPublicKeyInfo ::= SEQUENCE { algorithm, key }
				byte[] algId = Arrays.copyOfRange(spki, seq, seq + headerLen(spki, seq) + contentLen(spki, seq));
				PrivateKey k = pkcs8Key(der(0x30, new byte[]{0x02, 0x01, 0x00}, algId, der(0x04, der)), alg);
				if (isPair(k, c)) return k;
			} catch (Exception e) {
				last = e;
			}
		}
		if (last != null) throw new IOException("can't read the private key: " + message(last));
		throw new IOException("the private key does not belong to this certificate");
	}

	private static PrivateKey pkcs8Key(byte[] der, @Nullable String alg) throws Exception {
		PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(der);
		if (alg != null) return KeyFactory.getInstance(alg).generatePrivate(spec);
		try {
			return KeyFactory.getInstance("RSA").generatePrivate(spec);
		} catch (Exception ex) {
			return KeyFactory.getInstance("EC").generatePrivate(spec);
		}
	}

	/** True when [key] is the private half of the certificate's public key (signs what it verifies). */
	private static boolean isPair(PrivateKey key, X509Certificate cert) {
		try {
			String alg = "RSA".equals(key.getAlgorithm()) ? "SHA256withRSA" : "SHA256withECDSA";
			byte[] probe = "xFermaTube".getBytes(StandardCharsets.UTF_8);
			Signature s = Signature.getInstance(alg);
			s.initSign(key);
			s.update(probe);
			byte[] sig = s.sign();
			Signature v = Signature.getInstance(alg);
			v.initVerify(cert.getPublicKey());
			v.update(probe);
			return v.verify(sig);
		} catch (Exception e) {
			return false;
		}
	}

	// ---- minimal DER (just enough to wrap a key into PKCS#8) ----

	private static int headerLen(byte[] b, int off) {
		int l = b[off + 1] & 0xff;
		return (l < 0x80) ? 2 : 2 + (l & 0x7f);
	}

	private static int contentLen(byte[] b, int off) {
		int l = b[off + 1] & 0xff;
		if (l < 0x80) return l;
		int n = l & 0x7f, len = 0;
		for (int i = 0; i < n; i++) len = (len << 8) | (b[off + 2 + i] & 0xff);
		return len;
	}

	private static byte[] der(int tag, byte[]... parts) {
		int len = 0;
		for (byte[] p : parts) len += p.length;
		java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(len + 6);
		out.write(tag);
		if (len < 0x80) {
			out.write(len);
		} else {
			int n = (len > 0xffffff) ? 4 : (len > 0xffff) ? 3 : (len > 0xff) ? 2 : 1;
			out.write(0x80 | n);
			for (int i = n - 1; i >= 0; i--) out.write((len >> (8 * i)) & 0xff);
		}
		for (byte[] p : parts) out.write(p, 0, p.length);
		return out.toByteArray();
	}

	// ---- writing helpers ----

	private static void writePem(File f, String type, List<X509Certificate> chain) throws Exception {
		StringBuilder sb = new StringBuilder();
		for (X509Certificate c : chain) sb.append(pem(type, c.getEncoded()));
		writeString(f, sb.toString());
	}

	private static void writeKeyPem(File f, PrivateKey key) throws Exception {
		writeString(f, pem("PRIVATE KEY", key.getEncoded()));
	}

	private static String pem(String type, byte[] der) {
		String b64 = Base64.encodeToString(der, Base64.NO_WRAP);
		StringBuilder sb = new StringBuilder("-----BEGIN ").append(type).append("-----\n");
		for (int i = 0; i < b64.length(); i += 64) sb.append(b64, i, Math.min(i + 64, b64.length())).append('\n');
		return sb.append("-----END ").append(type).append("-----\n").toString();
	}

	private static void writeString(File f, String s) throws IOException {
		try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
			out.write(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
		}
	}

	// ---- misc ----

	private static boolean looksLikePkcs12(String name, byte[] bytes) {
		String n = name.toLowerCase(Locale.US);
		if (n.endsWith(".p12") || n.endsWith(".pfx")) return true;
		// PKCS#12 is DER (a SEQUENCE, 0x30) like a DER certificate; PEM starts with "-----".
		if (!isDer(bytes)) return false;
		try {
			return parseCerts(bytes).isEmpty();
		} catch (Exception e) {
			return true;
		}
	}

	private static String baseName(String fileName) {
		String n = fileName;
		int dot = n.lastIndexOf('.');
		if (dot > 0) n = n.substring(0, dot);
		n = n.replaceAll("[^A-Za-z0-9 ._-]", "_").trim();
		if (n.isEmpty()) n = "certificate";
		return n;
	}

	private static File newDir(Context ctx, String base) {
		File dir = new File(ctx.getFilesDir(), DIR);
		dir.mkdirs();
		File d = new File(dir, safe(base));
		int n = 2;
		while (d.exists()) d = new File(dir, safe(base) + " (" + (n++) + ")");
		d.mkdirs();
		return d;
	}

	private static String safe(String name) {
		String s = name.replaceAll("[^A-Za-z0-9 ._()-]", "_").trim();
		if (s.length() > 40) s = s.substring(0, 40).trim();
		return s.isEmpty() ? "certificate" : s;
	}

	private static String fileName(Context ctx, Uri uri) {
		String name = null;
		try (android.database.Cursor c = ctx.getContentResolver().query(uri, null, null, null, null)) {
			if (c != null && c.moveToFirst()) {
				int i = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
				if (i >= 0) name = c.getString(i);
			}
		} catch (Exception ignored) {
		}
		if (name == null) name = uri.getLastPathSegment();
		return name == null ? "certificate" : name;
	}

	private static byte[] readAll(InputStream in) throws IOException {
		java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
		byte[] buf = new byte[8192];
		int n;
		while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
		return out.toByteArray();
	}

	private static void deleteRecursively(File f) {
		if (f == null) return;
		File[] kids = f.listFiles();
		if (kids != null) for (File k : kids) deleteRecursively(k);
		//noinspection ResultOfMethodCallIgnored
		f.delete();
	}

	private static String message(@NonNull Throwable t) {
		Throwable c = t;
		while (c.getCause() != null && c.getCause() != c) c = c.getCause();
		String m = c.getMessage();
		return (m == null || m.isEmpty()) ? c.getClass().getSimpleName() : m;
	}
}
