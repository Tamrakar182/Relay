//go:build relay_jni

#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include "_cgo_export.h"

#define FN(ret, name) JNIEXPORT ret JNICALL Java_np_com_manjultamrakar_relay_nativenet_Native_##name
#define INVALID (-2)

typedef struct { void *p; jsize n; } bytes;

static int take(JNIEnv *env, jbyteArray a, bytes *b) {
	b->p = NULL;
	b->n = a ? (*env)->GetArrayLength(env, a) : 0;
	if (b->n == 0) return 1;
	b->p = malloc((size_t)b->n);
	if (!b->p) return 0;
	(*env)->GetByteArrayRegion(env, a, 0, b->n, b->p);
	return 1;
}

static void *slice(JNIEnv *env, jobject buf, jint off, jint len) {
	char *p = buf ? (*env)->GetDirectBufferAddress(env, buf) : NULL;
	jlong cap = p ? (*env)->GetDirectBufferCapacity(env, buf) : 0;
	if (off < 0 || len <= 0 || (jlong)off + len > cap) return NULL;
	return p + off;
}

typedef int64_t (*getter)(int64_t, void *, int64_t);

static jbyteArray read_out(JNIEnv *env, getter g, jlong h) {
	int64_t cap = 1024;
	for (;;) {
		void *p = malloc((size_t)cap);
		if (!p) return NULL;
		int64_t n = g(h, p, cap);
		if (n > cap) { free(p); cap = n; continue; }
		jbyteArray out = NULL;
		if (n >= 0 && (out = (*env)->NewByteArray(env, (jsize)n)))
			(*env)->SetByteArrayRegion(env, out, 0, (jsize)n, p);
		free(p);
		return out;
	}
}

FN(jlong, abiVersion)(JNIEnv *e, jclass c) { return rn_abi_version(); }
FN(jlong, liveHandles)(JNIEnv *e, jclass c) { return rn_live_handles(); }
FN(void, free)(JNIEnv *e, jclass c, jlong h) { rn_free(h); }
FN(jlong, contextNew)(JNIEnv *e, jclass c, jlong ms) { return rn_context_new(ms); }
FN(void, contextCancel)(JNIEnv *e, jclass c, jlong h) { rn_context_cancel(h); }

FN(jbyteArray, identityGenerate)(JNIEnv *env, jclass c) {
	jbyte seed[32];
	jbyteArray out = NULL;
	if (rn_identity_generate(seed, sizeof seed) == sizeof seed && (out = (*env)->NewByteArray(env, sizeof seed)))
		(*env)->SetByteArrayRegion(env, out, 0, sizeof seed, seed);
	volatile jbyte *v = seed;
	for (size_t i = 0; i < sizeof seed; i++) v[i] = 0;
	return out;
}

FN(jlong, identityOpen)(JNIEnv *env, jclass c, jbyteArray seed) {
	bytes b;
	if (!take(env, seed, &b)) return INVALID;
	jlong r = rn_identity_open(b.p, b.n);
	volatile char *v = b.p;
	for (jsize i = 0; i < b.n; i++) v[i] = 0;
	free(b.p);
	return r;
}

FN(jbyteArray, identityId)(JNIEnv *env, jclass c, jlong h) { return read_out(env, rn_identity_id, h); }

#define ONE_ARG(name, call)                                       \
	FN(jlong, name)(JNIEnv *env, jclass c, jlong h, jbyteArray a) { \
		bytes b;                                                      \
		if (!take(env, a, &b)) return INVALID;                        \
		jlong r = call(h, b.p, b.n);                                  \
		free(b.p);                                                    \
		return r;                                                     \
	}

ONE_ARG(listen, rn_listen)
ONE_ARG(listenerAllow, rn_listener_allow)
ONE_ARG(tailcatDial, rn_tailcat_dial)

FN(jlong, setInterfaces)(JNIEnv *env, jclass c, jbyteArray a) {
	bytes b;
	if (!take(env, a, &b)) return INVALID;
	jlong r = rn_set_interfaces(b.p, b.n);
	free(b.p);
	return r;
}

FN(jlong, listenerPort)(JNIEnv *e, jclass c, jlong h) { return rn_listener_port(h); }
FN(jlong, accept)(JNIEnv *e, jclass c, jlong ctx, jlong h) { return rn_accept(ctx, h); }

FN(jlong, dial)(JNIEnv *env, jclass c, jlong ctx, jlong id, jbyteArray addr, jbyteArray peer) {
	bytes a, p = {0};
	jlong r = INVALID;
	if (take(env, addr, &a) && take(env, peer, &p)) r = rn_dial(ctx, id, a.p, a.n, p.p, p.n);
	free(a.p);
	free(p.p);
	return r;
}

FN(jbyteArray, channelPeer)(JNIEnv *env, jclass c, jlong h) { return read_out(env, rn_channel_peer, h); }
FN(jbyteArray, channelMethod)(JNIEnv *env, jclass c, jlong h) { return read_out(env, rn_channel_method, h); }
ONE_ARG(tailcatListen, rn_tailcat_listen)
FN(jbyteArray, tailcatSave)(JNIEnv *env, jclass c, jlong h) { return read_out(env, rn_tailcat_save, h); }
FN(jbyteArray, tailcatAddress)(JNIEnv *env, jclass c, jlong h) { return read_out(env, rn_tailcat_address, h); }

FN(jlong, connect)(JNIEnv *env, jclass c, jlong ctx, jlong id, jlong ch, jbyteArray peer, jboolean initiator, jbyteArray stun) {
	bytes p, s = {0};
	jlong r = INVALID;
	if (take(env, peer, &p) && take(env, stun, &s))
		r = rn_connect(ctx, id, ch, p.p, p.n, initiator ? 1 : 0, s.p, s.n);
	free(p.p);
	free(s.p);
	return r;
}

FN(jlong, sessionNextState)(JNIEnv *e, jclass c, jlong ctx, jlong h) { return rn_session_next_state(ctx, h); }
FN(jbyteArray, sessionPeer)(JNIEnv *env, jclass c, jlong h) { return read_out(env, rn_session_peer, h); }
FN(jbyteArray, sessionInfo)(JNIEnv *env, jclass c, jlong h) { return read_out(env, rn_session_info, h); }
FN(jlong, streamOpen)(JNIEnv *e, jclass c, jlong ctx, jlong h, jboolean uni) { return rn_stream_open(ctx, h, uni ? 1 : 0); }
FN(jlong, streamAccept)(JNIEnv *e, jclass c, jlong ctx, jlong h, jboolean uni) { return rn_stream_accept(ctx, h, uni ? 1 : 0); }

FN(jlong, streamRead)(JNIEnv *env, jclass c, jlong h, jobject buf, jint off, jint len) {
	void *p = slice(env, buf, off, len);
	return p ? rn_stream_read(h, p, len) : INVALID;
}
FN(jlong, streamWrite)(JNIEnv *env, jclass c, jlong h, jobject buf, jint off, jint len) {
	void *p = slice(env, buf, off, len);
	return p ? rn_stream_write(h, p, len) : INVALID;
}
FN(jlong, streamFinish)(JNIEnv *e, jclass c, jlong h) { return rn_stream_finish(h); }
FN(void, streamAbort)(JNIEnv *e, jclass c, jlong h) { rn_stream_abort(h); }

FN(jlong, streamPriority)(JNIEnv *e, jclass c, jlong h, jint urgency) { return rn_stream_priority(h, urgency); }
ONE_ARG(datagramSend, rn_datagram_send)
FN(jlong, datagramReceive)(JNIEnv *env, jclass c, jlong ctx, jlong h, jobject buf, jint off, jint len) {
	void *p = slice(env, buf, off, len);
	return p ? rn_datagram_receive(ctx, h, p, len) : INVALID;
}

FN(jlong, tailscaleStart)(JNIEnv *env, jclass c, jbyteArray a) {
	bytes b;
	if (!take(env, a, &b)) return INVALID;
	jlong r = rn_tailscale_start(b.p, b.n);
	volatile char *v = b.p;
	for (jsize i = 0; i < b.n; i++) v[i] = 0;
	free(b.p);
	return r;
}
FN(jlong, tailscaleWait)(JNIEnv *e, jclass c, jlong ctx, jlong h, jlong seen) { return rn_tailscale_wait(ctx, h, seen); }
FN(jbyteArray, tailscaleStatus)(JNIEnv *env, jclass c, jlong h) { return read_out(env, rn_tailscale_status, h); }
FN(jbyteArray, tailscaleSave)(JNIEnv *env, jclass c, jlong h) { return read_out(env, rn_tailscale_save, h); }
FN(jlong, tailscaleListen)(JNIEnv *e, jclass c, jlong h, jlong id) { return rn_tailscale_listen(h, id); }
FN(jlong, tailscaleDial)(JNIEnv *env, jclass c, jlong ctx, jlong h, jlong id, jbyteArray addr, jbyteArray peer) {
	bytes a, p = {0};
	jlong r = INVALID;
	if (take(env, addr, &a) && take(env, peer, &p)) r = rn_tailscale_dial(ctx, h, id, a.p, a.n, p.p, p.n);
	free(a.p);
	free(p.p);
	return r;
}
