// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#include <chiaki/videoreceiver.h>
#include <chiaki/time.h>
#include <chiaki/session.h>
#include <chiaki/streamconnection.h>

#include <stdio.h>
#include <string.h>

static ChiakiErrorCode chiaki_video_receiver_flush_frame(ChiakiVideoReceiver *video_receiver);

static void console_report_corrupt(void *user, ChiakiSeqNum16 start, ChiakiSeqNum16 end)
{
	ChiakiSession *session = user;
	stream_connection_send_corrupt_frame(&session->stream_connection, start, end);
}

static ChiakiErrorCode console_request_keyframe(void *user)
{
	ChiakiSession *session = user;
	return stream_connection_send_idr_request(&session->stream_connection);
}

CHIAKI_EXPORT void chiaki_video_receiver_init(ChiakiVideoReceiver *video_receiver, struct chiaki_session_t *session, ChiakiPacketStats *packet_stats)
{
	video_receiver->session = session;
	video_receiver->log = session->log;
	video_receiver->console.report_corrupt = console_report_corrupt;
	video_receiver->console.request_keyframe = console_request_keyframe;
	video_receiver->console.user = session;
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
	video_receiver->header_resend = false;
	video_receiver->frame_gaps = 0;
	video_receiver->last_recovery_ms = 0;
	video_receiver->keyframes_seen = 0;
	video_receiver->idr_recovered = 0;
	video_receiver->frames_held = 0;
	video_receiver->loss_mode = CHIAKI_LOSS_MODE_SHOW;
	chiaki_loss_recovery_init(&video_receiver->recovery);
	video_receiver->refs_missing = 0;
	video_receiver->refs_recovered = 0;
	video_receiver->packets_late = 0;
	memset(&video_receiver->debug, 0, sizeof(video_receiver->debug));
	ChiakiErrorCode err = chiaki_mutex_init(&video_receiver->debug_mutex, false);
	if(err != CHIAKI_ERR_SUCCESS)
		CHIAKI_LOGE(video_receiver->log, "Failed to init the diagnostics mutex");
	chiaki_bitstream_init(&video_receiver->bitstream, video_receiver->log, false);
	chiaki_reference_frames_reset(&video_receiver->references);

	chiaki_frame_processor_init(&video_receiver->frame_processor, video_receiver->log);
	video_receiver->packet_stats = packet_stats;
}

CHIAKI_EXPORT void chiaki_video_receiver_fini(ChiakiVideoReceiver *video_receiver)
{
	for(size_t i=0; i<video_receiver->profiles_count; i++)
		free(video_receiver->profiles[i].header);
	chiaki_frame_processor_fini(&video_receiver->frame_processor);
	chiaki_mutex_fini(&video_receiver->debug_mutex);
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

CHIAKI_EXPORT void chiaki_video_receiver_set_loss_mode(ChiakiVideoReceiver *video_receiver, ChiakiLossMode mode)
{
	video_receiver->loss_mode = mode;
}

static void request_keyframe_if_due(ChiakiVideoReceiver *video_receiver)
{
	uint64_t now = chiaki_time_now_monotonic_ms();
	if(!chiaki_loss_recovery_should_request(&video_receiver->recovery, video_receiver->loss_mode, now))
		return;
	ChiakiErrorCode err = video_receiver->console.request_keyframe(video_receiver->console.user);
	if(err != CHIAKI_ERR_SUCCESS)
		CHIAKI_LOGW(video_receiver->log, "Keyframe request failed: %s", chiaki_error_string(err));
	// Counted even when sending failed, so a broken link is not retried per frame.
	chiaki_loss_recovery_requested(&video_receiver->recovery, now);
	video_receiver->waiting_for_idr = true;
	video_receiver->idr_request_last_ms = now;
	video_receiver->idr_requests++;
}

// A PS4 always streams H.264, whatever codec the profile asks for.
static bool stream_is_h265(ChiakiVideoReceiver *video_receiver)
{
	return video_receiver->session->connect_info.ps5
			&& chiaki_codec_is_h265(video_receiver->session->connect_info.video_profile.codec);
}

static void read_stream_header(ChiakiVideoReceiver *video_receiver, ChiakiVideoProfile *profile)
{
	chiaki_bitstream_init(&video_receiver->bitstream, video_receiver->log, stream_is_h265(video_receiver));
	chiaki_reference_frames_reset(&video_receiver->references);
	bool valid = chiaki_bitstream_header(&video_receiver->bitstream, profile->header, (unsigned int)profile->header_sz);
	if(!valid)
		CHIAKI_LOGW(video_receiver->log, "Could not read the video header, lost references will not be detected");
	video_receiver->recovery.grace_ms = valid ? CHIAKI_LOSS_REPAIR_GRACE_MS : 0;
}

static void picture_damaged(ChiakiVideoReceiver *video_receiver)
{
	chiaki_loss_recovery_damage(&video_receiver->recovery, chiaki_time_now_monotonic_ms());
	request_keyframe_if_due(video_receiver);
}

static void receive_packet(ChiakiVideoReceiver *video_receiver, ChiakiTakionAVPacket *packet)
{
	// Read once: the setting can change from another thread while the stream runs, and
	// a second read could see 0 and divide by it.
	unsigned int loss_every = video_receiver->artificial_loss_every;
	if(loss_every > 0)
	{
		video_receiver->artificial_loss_counter++;
		if(video_receiver->artificial_loss_counter % loss_every == 0)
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
		video_receiver->packets_late++;
		CHIAKI_LOGD(video_receiver->log, "Video Receiver received old frame packet");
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
		read_stream_header(video_receiver, profile);
		if(video_receiver->session->video_sample_cb)
			video_receiver->session->video_sample_cb(profile->header, profile->header_sz, video_receiver->session->video_sample_cb_user);
		video_receiver->header_resend = false; // just sent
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
			// Tells the console which frames not to build on anymore.
			CHIAKI_LOGD(video_receiver->log, "Detected missing or corrupt frame(s) from %d to %d", next_frame_expected, (int)frame_index);
			video_receiver->console.report_corrupt(video_receiver->console.user, next_frame_expected, (ChiakiSeqNum16)(frame_index - 1));

			// Frames that arrived but were unusable have been counted when flushed.
			if(video_receiver->frame_index_cur < 0
					|| chiaki_seq_num_16_gt(frame_index, (ChiakiSeqNum16)(video_receiver->frame_index_cur + 1)))
			{
				video_receiver->frame_gaps++;
				picture_damaged(video_receiver);
			}
		}

		video_receiver->frame_index_cur = frame_index;
		if(chiaki_frame_processor_alloc_frame(&video_receiver->frame_processor, packet) != CHIAKI_ERR_SUCCESS)
			CHIAKI_LOGW(video_receiver->log, "Failed to set up frame %d", (int)frame_index);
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

// The counters belong to the receiving thread. Others read a copy, so that the
// lock is never held while a frame is on its way into the decoder.
static void publish_debug(ChiakiVideoReceiver *video_receiver)
{
	ChiakiVideoReceiverDebug debug = {
		.idr_requests = video_receiver->idr_requests,
		.fec_failures = video_receiver->fec_failures,
		.frame_gaps = video_receiver->frame_gaps,
		.last_recovery_ms = video_receiver->last_recovery_ms,
		.keyframes_seen = video_receiver->keyframes_seen,
		.idr_recovered = video_receiver->idr_recovered,
		.waiting_for_idr = video_receiver->waiting_for_idr,
		.frames_held = video_receiver->frames_held,
		.refs_missing = video_receiver->refs_missing,
		.refs_recovered = video_receiver->refs_recovered,
		.packets_late = video_receiver->packets_late
	};
	chiaki_mutex_lock(&video_receiver->debug_mutex);
	video_receiver->debug = debug;
	chiaki_mutex_unlock(&video_receiver->debug_mutex);
}

CHIAKI_EXPORT void chiaki_video_receiver_av_packet(ChiakiVideoReceiver *video_receiver, ChiakiTakionAVPacket *packet)
{
	receive_packet(video_receiver, packet);
	publish_debug(video_receiver);
}

// A keyframe is the only thing that repairs the picture, and "the next frame decoded
// fine" is not one: a delta frame can be complete per FEC and still lean on data
// that never arrived. So the NAL units are read here and the answer is explicit.
static bool frame_is_keyframe(ChiakiVideoReceiver *video_receiver, const uint8_t *data, size_t size)
{
	bool h265 = stream_is_h265(video_receiver);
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
		picture_damaged(video_receiver);
		return CHIAKI_ERR_UNKNOWN;
	}

	// TODO: Error Concealment on CHIAKI_FRAME_PROCESSOR_FLUSH_RESULT_FEC_FAILED

	bool succ = flush_result != CHIAKI_FRAME_PROCESSOR_FLUSH_RESULT_FEC_FAILED;
	bool keyframe = succ && frame_is_keyframe(video_receiver, frame, frame_size);
	ChiakiReferenceState reference = succ && !keyframe
			? chiaki_bitstream_check_reference(&video_receiver->bitstream, &video_receiver->references,
					(ChiakiSeqNum16)video_receiver->frame_index_cur, frame, (unsigned int)frame_size)
			: CHIAKI_REFERENCE_UNKNOWN;
	uint64_t now = chiaki_time_now_monotonic_ms();

	if(!succ)
	{
		// Part of this frame never arrived, so what follows is suspect.
		video_receiver->fec_failures++;
		picture_damaged(video_receiver);
	}
	else if(keyframe)
	{
		video_receiver->keyframes_seen++;
		chiaki_reference_frames_reset(&video_receiver->references);
		chiaki_loss_recovery_keyframe(&video_receiver->recovery, now);
		if(video_receiver->waiting_for_idr)
		{
			video_receiver->waiting_for_idr = false;
			video_receiver->idr_recovered++;
			video_receiver->last_recovery_ms = (unsigned int)(now - video_receiver->idr_request_last_ms);
			CHIAKI_LOGI(video_receiver->log, "Keyframe arrived %u ms after the request", video_receiver->last_recovery_ms);
		}
	}
	else if(reference == CHIAKI_REFERENCE_MISSING)
	{
		// Complete in itself, but built on a frame the decoder does not have whole.
		// Not counted as complete either, so the console hears about it too.
		succ = false;
		video_receiver->refs_missing++;
		picture_damaged(video_receiver);
	}
	else if(reference == CHIAKI_REFERENCE_INTACT)
	{
		if(video_receiver->recovery.damaged)
		{
			video_receiver->refs_recovered++;
			video_receiver->waiting_for_idr = false;
		}
		chiaki_loss_recovery_keyframe(&video_receiver->recovery, now);
	}
	else
		request_keyframe_if_due(video_receiver);

	if(!keyframe && !chiaki_loss_recovery_should_present(&video_receiver->recovery, video_receiver->loss_mode, now))
	{
		// The decoder never gets it, so the console must not build on it either.
		succ = false;
		video_receiver->frames_held++;
	}
	else if(video_receiver->session->video_sample_cb)
	{
		if(keyframe && video_receiver->header_resend && video_receiver->profile_cur >= 0)
		{
			ChiakiVideoProfile *profile = video_receiver->profiles + video_receiver->profile_cur;
			CHIAKI_LOGI(video_receiver->log, "Sending the stream header again before the keyframe");
			video_receiver->session->video_sample_cb(profile->header, profile->header_sz, video_receiver->session->video_sample_cb_user);
			video_receiver->header_resend = false;
		}
		bool cb_succ = video_receiver->session->video_sample_cb(frame, frame_size, video_receiver->session->video_sample_cb_user);
		if(!cb_succ)
		{
			succ = false;
			video_receiver->header_resend = true;
			CHIAKI_LOGW(video_receiver->log, "Video callback did not process frame successfully.");
			picture_damaged(video_receiver);
		}
		else if(succ && (reference != CHIAKI_REFERENCE_UNKNOWN || keyframe || !video_receiver->recovery.damaged))
			chiaki_reference_frames_add(&video_receiver->references, (ChiakiSeqNum16)video_receiver->frame_index_cur);
	}

	video_receiver->frame_index_prev = video_receiver->frame_index_cur;

	if(succ)
		video_receiver->frame_index_prev_complete = video_receiver->frame_index_cur;

	return CHIAKI_ERR_SUCCESS;
}

CHIAKI_EXPORT void chiaki_video_receiver_get_debug(ChiakiVideoReceiver *video_receiver, ChiakiVideoReceiverDebug *debug)
{
	chiaki_mutex_lock(&video_receiver->debug_mutex);
	*debug = video_receiver->debug;
	chiaki_mutex_unlock(&video_receiver->debug_mutex);
}
