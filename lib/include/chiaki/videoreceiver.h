// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#ifndef CHIAKI_VIDEORECEIVER_H
#define CHIAKI_VIDEORECEIVER_H

#include "common.h"
#include "log.h"
#include "video.h"
#include "takion.h"
#include "frameprocessor.h"
#include "lossrecovery.h"
#include "bitstream.h"
#include "thread.h"

#ifdef __cplusplus
extern "C" {
#endif

#define CHIAKI_VIDEO_PROFILES_MAX 8

/** What the receiver tells the console. Replaceable so that it can be tested alone. */
typedef struct chiaki_video_receiver_console_t
{
	void (*report_corrupt)(void *user, ChiakiSeqNum16 start, ChiakiSeqNum16 end);
	ChiakiErrorCode (*request_keyframe)(void *user);
	void *user;
} ChiakiVideoReceiverConsole;

typedef struct chiaki_video_receiver_debug_t
{
	unsigned int idr_requests;
	unsigned int fec_failures;
	unsigned int frame_gaps;
	unsigned int last_recovery_ms;
	unsigned int keyframes_seen;
	unsigned int idr_recovered;
	bool waiting_for_idr;
	unsigned int frames_held;
	unsigned int refs_missing;
	unsigned int refs_recovered;
	unsigned int packets_late;
} ChiakiVideoReceiverDebug;

typedef struct chiaki_video_receiver_t
{
	unsigned int artificial_loss_every;
	unsigned int artificial_loss_counter;
	struct chiaki_session_t *session;
	ChiakiLog *log;
	ChiakiVideoProfile profiles[CHIAKI_VIDEO_PROFILES_MAX];
	size_t profiles_count;
	int profile_cur; // < 1 if no profile selected yet, else index in profiles
	// The decoder refused a frame (a new decoder, a lost surface, a codec error): give it
	// the stream header again before the next keyframe, it may never have had it.
	bool header_resend;

	int32_t frame_index_cur; // frame that is currently being filled
	int32_t frame_index_prev; // last frame that has been at least partially decoded
	int32_t frame_index_prev_complete; // last frame that has been completely decoded
	ChiakiFrameProcessor frame_processor;
	ChiakiPacketStats *packet_stats;

	// What to do about a damaged picture, written by the UI thread.
	ChiakiLossMode loss_mode;
	ChiakiLossRecovery recovery;
	bool waiting_for_idr; // a request is out and no keyframe has arrived yet
	uint64_t idr_request_last_ms;

	ChiakiVideoReceiverConsole console;

	// Which frames the decoder has whole, to tell whether a delta frame can be trusted.
	ChiakiBitstream bitstream;
	ChiakiReferenceFrames references;

	// Counters for the on-screen diagnostics: what broke, how often it was asked to
	// repair, and how long the repair took the last time it worked.
	unsigned int idr_requests;
	unsigned int fec_failures;
	unsigned int frame_gaps;
	unsigned int last_recovery_ms;
	unsigned int keyframes_seen;
	unsigned int idr_recovered;
	unsigned int frames_held;
	unsigned int refs_missing; // delta frames built on one that never arrived
	unsigned int refs_recovered; // damaged stretches the console fixed without a keyframe
	unsigned int packets_late; // arrived after a newer frame had started

	// Copy of the counters above for other threads.
	ChiakiMutex debug_mutex;
	ChiakiVideoReceiverDebug debug;
} ChiakiVideoReceiver;

/**
 * Snapshot of the recovery counters, for the debug overlay.
 */
CHIAKI_EXPORT void chiaki_video_receiver_get_debug(ChiakiVideoReceiver *video_receiver, ChiakiVideoReceiverDebug *debug);

CHIAKI_EXPORT void chiaki_video_receiver_init(ChiakiVideoReceiver *video_receiver, struct chiaki_session_t *session, ChiakiPacketStats *packet_stats);
CHIAKI_EXPORT void chiaki_video_receiver_fini(ChiakiVideoReceiver *video_receiver);

/**
 * Called after receiving the Stream Info Packet.
 *
 * @param video_receiver
 * @param profiles Array of profiles. Ownership of the contained header buffers will be transferred to the ChiakiVideoReceiver!
 * @param profiles_count must be <= CHIAKI_VIDEO_PROFILES_MAX
 */
CHIAKI_EXPORT void chiaki_video_receiver_stream_info(ChiakiVideoReceiver *video_receiver, ChiakiVideoProfile *profiles, size_t profiles_count);

CHIAKI_EXPORT void chiaki_video_receiver_av_packet(ChiakiVideoReceiver *video_receiver, ChiakiTakionAVPacket *packet);

/**
 * Drops one out of every @p every_n video packets before they reach the frame
 * processor, and none when @p every_n is 0. Exists to reproduce the artefacts a
 * bad network causes, so the recovery path can be verified on purpose instead of
 * waiting for the Wi-Fi to misbehave.
 */
CHIAKI_EXPORT void chiaki_video_receiver_set_artificial_loss(ChiakiVideoReceiver *video_receiver, unsigned int every_n);

CHIAKI_EXPORT void chiaki_video_receiver_set_loss_mode(ChiakiVideoReceiver *video_receiver, ChiakiLossMode mode);

static inline ChiakiVideoReceiver *chiaki_video_receiver_new(struct chiaki_session_t *session, ChiakiPacketStats *packet_stats)
{
	ChiakiVideoReceiver *video_receiver = CHIAKI_NEW(ChiakiVideoReceiver);
	if(!video_receiver)
		return NULL;
	chiaki_video_receiver_init(video_receiver, session, packet_stats);
	return video_receiver;
}

static inline void chiaki_video_receiver_free(ChiakiVideoReceiver *video_receiver)
{
	if(!video_receiver)
		return;
	chiaki_video_receiver_fini(video_receiver);
	free(video_receiver);
}

#ifdef __cplusplus
}
#endif

#endif // CHIAKI_VIDEORECEIVER_H
