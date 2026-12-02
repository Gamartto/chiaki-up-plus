// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#include <chiaki/videoreceiver.h>
#include <chiaki/time.h>
#include <chiaki/session.h>

#include <stdio.h>
#include <string.h>

static ChiakiErrorCode chiaki_video_receiver_flush_frame(ChiakiVideoReceiver *video_receiver);
static void chiaki_video_receiver_request_idr(ChiakiVideoReceiver *video_receiver, const char *reason);

CHIAKI_EXPORT void chiaki_video_receiver_init(ChiakiVideoReceiver *video_receiver, struct chiaki_session_t *session, ChiakiPacketStats *packet_stats)
{
	video_receiver->session = session;
	video_receiver->log = session->log;
	memset(video_receiver->profiles, 0, sizeof(video_receiver->profiles));
	video_receiver->profiles_count = 0;
	video_receiver->profile_cur = -1;

	video_receiver->frame_index_cur = -1;
	video_receiver->frame_index_prev = -1;
	video_receiver->frame_index_prev_complete = 0;

	video_receiver->artificial_loss_every = 0;
	video_receiver->artificial_loss_counter = 0;
	video_receiver->waiting_for_idr = false;
	video_receiver->idr_request_last_ms = 0;
	video_receiver->idr_requests = 0;
	video_receiver->fec_failures = 0;
	video_receiver->frame_gaps = 0;
	video_receiver->last_recovery_ms = 0;
	video_receiver->keyframes_seen = 0;
	video_receiver->idr_recovered = 0;

	chiaki_frame_processor_init(&video_receiver->frame_processor, video_receiver->log);
	video_receiver->packet_stats = packet_stats;
}

CHIAKI_EXPORT void chiaki_video_receiver_fini(ChiakiVideoReceiver *video_receiver)
{
	for(size_t i=0; i<video_receiver->profiles_count; i++)
		free(video_receiver->profiles[i].header);
	chiaki_frame_processor_fini(&video_receiver->frame_processor);
}

CHIAKI_EXPORT void chiaki_video_receiver_stream_info(ChiakiVideoReceiver *video_receiver, ChiakiVideoProfile *profiles, size_t profiles_count)
{
	if(video_receiver->profiles_count > 0)
	{
		CHIAKI_LOGE(video_receiver->log, "Video Receiver profiles already set");
		return;
	}

	memcpy(video_receiver->profiles, profiles, profiles_count * sizeof(ChiakiVideoProfile));
	video_receiver->profiles_count = profiles_count;

	CHIAKI_LOGI(video_receiver->log, "Video Profiles:");
	for(size_t i=0; i<video_receiver->profiles_count; i++)
	{
		ChiakiVideoProfile *profile = &video_receiver->profiles[i];
		CHIAKI_LOGI(video_receiver->log, "  %zu: %ux%u", i, profile->width, profile->height);
		//chiaki_log_hexdump(video_receiver->log, CHIAKI_LOG_DEBUG, profile->header, profile->header_sz);
	}
}

CHIAKI_EXPORT void chiaki_video_receiver_set_artificial_loss(ChiakiVideoReceiver *video_receiver, unsigned int every_n)
{
	video_receiver->artificial_loss_every = every_n;
	video_receiver->artificial_loss_counter = 0;
}

CHIAKI_EXPORT void chiaki_video_receiver_av_packet(ChiakiVideoReceiver *video_receiver, ChiakiTakionAVPacket *packet)
{
	if(video_receiver->artificial_loss_every > 0)
	{
		video_receiver->artificial_loss_counter++;
		if(video_receiver->artificial_loss_counter % video_receiver->artificial_loss_every == 0)
		{
			CHIAKI_LOGD(video_receiver->log, "Artificial loss: dropping video packet %u",
					video_receiver->artificial_loss_counter);
			return;
		}
	}

	// old frame?
	ChiakiSeqNum16 frame_index = packet->frame_index;
	if(video_receiver->frame_index_cur >= 0
		&& chiaki_seq_num_16_lt(frame_index, (ChiakiSeqNum16)video_receiver->frame_index_cur))
	{
		CHIAKI_LOGW(video_receiver->log, "Video Receiver received old frame packet");
		return;
	}

	// check adaptive stream index
	if(video_receiver->profile_cur < 0 || video_receiver->profile_cur != packet->adaptive_stream_index)
	{
		if(packet->adaptive_stream_index >= video_receiver->profiles_count)
		{
			CHIAKI_LOGE(video_receiver->log, "Packet has invalid adaptive stream index %lu >= %lu",
					(unsigned int)packet->adaptive_stream_index,
					(unsigned int)video_receiver->profiles_count);
			return;
		}
		video_receiver->profile_cur = packet->adaptive_stream_index;

		ChiakiVideoProfile *profile = video_receiver->profiles + video_receiver->profile_cur;
		CHIAKI_LOGI(video_receiver->log, "Switched to profile %d, resolution: %ux%u", video_receiver->profile_cur, profile->width, profile->height);
		if(video_receiver->session->video_sample_cb)
			video_receiver->session->video_sample_cb(profile->header, profile->header_sz, video_receiver->session->video_sample_cb_user);
	}

	// next frame?
	if(video_receiver->frame_index_cur < 0 ||
		chiaki_seq_num_16_gt(frame_index, (ChiakiSeqNum16)video_receiver->frame_index_cur))
	{
		if(video_receiver->packet_stats)
			chiaki_frame_processor_report_packet_stats(&video_receiver->frame_processor, video_receiver->packet_stats);

		// last frame not flushed yet?
		if(video_receiver->frame_index_cur >= 0 && video_receiver->frame_index_prev != video_receiver->frame_index_cur)
			chiaki_video_receiver_flush_frame(video_receiver);

		ChiakiSeqNum16 next_frame_expected = (ChiakiSeqNum16)(video_receiver->frame_index_prev_complete + 1);
		if(chiaki_seq_num_16_gt(frame_index, next_frame_expected)
			&& !(frame_index == 1 && video_receiver->frame_index_cur < 0)) // ok for frame 1
		{
			CHIAKI_LOGW(video_receiver->log, "Detected missing or corrupt frame(s) from %d to %d", next_frame_expected, (int)frame_index);
			stream_connection_send_corrupt_frame(&video_receiver->session->stream_connection, next_frame_expected, frame_index - 1);

			// Losing whole frames breaks the picture exactly like a failed FEC does,
			// and until now this path told the console about the gap but never asked
			// it for the one thing that repairs it.
			video_receiver->frame_gaps++;
			char reason[64];
			snprintf(reason, sizeof(reason), "Frames %d to %d are missing", (int)next_frame_expected, (int)(frame_index - 1));
			chiaki_video_receiver_request_idr(video_receiver, reason);
		}

		video_receiver->frame_index_cur = frame_index;
		chiaki_frame_processor_alloc_frame(&video_receiver->frame_processor, packet);
	}

	chiaki_frame_processor_put_unit(&video_receiver->frame_processor, packet);

	// if we are currently building up a frame
	if(video_receiver->frame_index_cur != video_receiver->frame_index_prev)
	{
		// if we already have enough for the whole frame, flush it already
		if(chiaki_frame_processor_flush_possible(&video_receiver->frame_processor))
			chiaki_video_receiver_flush_frame(video_receiver);
	}
}

// Minimum gap between keyframe requests while the picture is still broken.
#define IDR_REQUEST_INTERVAL_MS 500


// A keyframe is the only thing that repairs the picture, and "the next frame decoded
// fine" is not one: a delta frame can be complete per FEC and still lean on data
// that never arrived. So the NAL units are read here and the answer is explicit.
static bool frame_is_keyframe(ChiakiVideoReceiver *video_receiver, const uint8_t *data, size_t size)
{
	bool h265 = video_receiver->session->connect_info.video_profile.codec == CHIAKI_CODEC_H265;
	size_t i = 0;
	while(i + 4 < size)
	{
		size_t start = 0;
		if(data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 1)
			start = 3;
		else if(data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 0 && data[i + 3] == 1)
			start = 4;

		if(!start)
		{
			i++;
			continue;
		}

		size_t nal = i + start;
		if(nal >= size)
			break;

		unsigned type = h265 ? ((data[nal] >> 1) & 0x3F) : (data[nal] & 0x1F);
		// HEVC: BLA_W_LP(16), BLA_W_RADL(17), BLA_N_LP(18), IDR_W_RADL(19),
		// IDR_N_LP(20), CRA(21). H.264: IDR(5).
		if(h265 ? (type >= 16 && type <= 21) : (type == 5))
			return true;

		i = nal;
	}
	return false;
}

// Ask for a keyframe, at most once per interval while the picture stays broken.
// Shared by the two ways a stream gets corrupted: a frame that arrives with failed
// FEC, and a gap where whole frames never arrived.
static void chiaki_video_receiver_request_idr(ChiakiVideoReceiver *video_receiver, const char *reason)
{
	uint64_t now = chiaki_time_now_monotonic_ms();
	if(video_receiver->waiting_for_idr && now - video_receiver->idr_request_last_ms < IDR_REQUEST_INTERVAL_MS)
		return;

	ChiakiErrorCode err = stream_connection_send_idr_request(&video_receiver->session->stream_connection);
	if(err == CHIAKI_ERR_SUCCESS)
	{
		video_receiver->waiting_for_idr = true;
		video_receiver->idr_request_last_ms = now;
		video_receiver->idr_requests++;
		CHIAKI_LOGW(video_receiver->log, "%s, requested a keyframe", reason);
	}
	else
		CHIAKI_LOGW(video_receiver->log, "%s, and the keyframe request failed: %s", reason, chiaki_error_string(err));
}

#define FLUSH_CORRUPT_FRAMES

static ChiakiErrorCode chiaki_video_receiver_flush_frame(ChiakiVideoReceiver *video_receiver)
{
	uint8_t *frame;
	size_t frame_size;
	ChiakiFrameProcessorFlushResult flush_result = chiaki_frame_processor_flush(&video_receiver->frame_processor, &frame, &frame_size);

	if(flush_result == CHIAKI_FRAME_PROCESSOR_FLUSH_RESULT_FAILED
#ifndef FLUSH_CORRUPT_FRAMES
		|| flush_result == CHIAKI_FRAME_PROCESSOR_FLUSH_RESULT_FEC_FAILED
#endif
		)
	{
		CHIAKI_LOGW(video_receiver->log, "Failed to complete frame %d", (int)video_receiver->frame_index_cur);
		return CHIAKI_ERR_UNKNOWN;
	}

	// TODO: Error Concealment on CHIAKI_FRAME_PROCESSOR_FLUSH_RESULT_FEC_FAILED

	bool succ = flush_result != CHIAKI_FRAME_PROCESSOR_FLUSH_RESULT_FEC_FAILED;

	if(!succ)
	{
		// Part of this frame never arrived, so everything after it is wrong until a
		// keyframe. The console sends one on its own schedule, which can be seconds
		// away; ask for it instead of waiting.
		video_receiver->fec_failures++;
		char reason[64];
		snprintf(reason, sizeof(reason), "Frame %d arrived incomplete", (int)video_receiver->frame_index_cur);
		chiaki_video_receiver_request_idr(video_receiver, reason);
	}
	else if(frame_is_keyframe(video_receiver, frame, frame_size))
	{
		video_receiver->keyframes_seen++;
		if(video_receiver->waiting_for_idr)
		{
			video_receiver->waiting_for_idr = false;
			video_receiver->idr_recovered++;
			video_receiver->last_recovery_ms = (unsigned int)(chiaki_time_now_monotonic_ms() - video_receiver->idr_request_last_ms);
			CHIAKI_LOGI(video_receiver->log, "Keyframe arrived %u ms after the request", video_receiver->last_recovery_ms);
		}
	}

	if(video_receiver->session->video_sample_cb)
	{
		bool cb_succ = video_receiver->session->video_sample_cb(frame, frame_size, video_receiver->session->video_sample_cb_user);
		if(!cb_succ)
		{
			succ = false;
			CHIAKI_LOGW(video_receiver->log, "Video callback did not process frame successfully.");
		}
	}

	video_receiver->frame_index_prev = video_receiver->frame_index_cur;

	if(succ)
		video_receiver->frame_index_prev_complete = video_receiver->frame_index_cur;

	return CHIAKI_ERR_SUCCESS;
}

CHIAKI_EXPORT void chiaki_video_receiver_get_debug(ChiakiVideoReceiver *video_receiver, ChiakiVideoReceiverDebug *debug)
{
	debug->idr_requests = video_receiver->idr_requests;
	debug->fec_failures = video_receiver->fec_failures;
	debug->frame_gaps = video_receiver->frame_gaps;
	debug->last_recovery_ms = video_receiver->last_recovery_ms;
	debug->keyframes_seen = video_receiver->keyframes_seen;
	debug->idr_recovered = video_receiver->idr_recovered;
	debug->waiting_for_idr = video_receiver->waiting_for_idr;
}
